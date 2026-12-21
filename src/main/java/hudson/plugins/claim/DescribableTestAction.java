package hudson.plugins.claim;

import hudson.Extension;
import hudson.model.*;
import hudson.tasks.Mailer;
import hudson.tasks.junit.TestAction;
import hudson.util.ListBoxModel;
import jenkins.model.Jenkins;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.Stapler;
import org.kohsuke.stapler.StaplerRequest2;

import java.util.*;


public abstract class DescribableTestAction extends TestAction implements Describable<DescribableTestAction> {

    public static final DescriptorImpl DESCRIPTOR = new DescriptorImpl();

    public final Descriptor<DescribableTestAction> getDescriptor() {
         return DESCRIPTOR;
    }

    private static Comparator<User> idComparator = Comparator.comparing(User::getId);
    private static Comparator<User> fullNameComparator = Comparator.comparing(User::getFullName)
                                                                   .thenComparing(idComparator);

    @Extension
    public static final class DescriptorImpl extends Descriptor<DescribableTestAction> {
        @Override
        public String getDisplayName() {
            return "Assignee";
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public ListBoxModel doFillAssigneeItems() {
            Jenkins.get().checkPermission(Jenkins.READ);
            // The job is looked up in the request ancestors rather than through an @AncestorInPath parameter, so
            // that this method keeps its signature. The fill URL is relative to the build (also for test claims).
            Job<?, ?> job = null;
            StaplerRequest2 request = Stapler.getCurrentRequest2();
            if (request != null) {
                job = request.findAncestorObject(Job.class);
            }
            return fillAssigneeItems(job);
        }

        /**
         * Lists the users a claim can be assigned to, the current user first.
         * @param job the job owning the claimed item, or null if unknown
         * @return the assignee list
         */
        ListBoxModel fillAssigneeItems(@CheckForNull Job<?, ?> job) {
            ListBoxModel items = new ListBoxModel();

            // sort in case the users are not already in sort order
            // with the current user at the top of the list
            String currentUserId = Jenkins.getAuthentication2().getName();
            User currentUser = null;
            if (currentUserId != null) {
                currentUser = User.get(currentUserId, false, Collections.emptyMap());
            }
            if (currentUser != null) {
                items.add(getUserDisplayName(currentUser), currentUser.getId());
            }

            ClaimPolicy.Settings settings = ClaimPolicy.Settings.current();
            ClaimPolicy.Access access = ClaimPolicy.currentAccess(job);
            if (ClaimPolicy.isSelfClaimOnlyApplicable(settings, access)) {
                return items;
            }

            Collection<User> c = User.getAll();
            if (currentUser != null) {
                c.remove(currentUser);
            }

            List<User> l = new ArrayList<>(c);
            l.sort(getComparator());
            for (User u : l) {
                if (settings.assigneesMustReadJob() && !access.canRead(u.getId())) {
                    continue;
                }
                items.add(getUserDisplayName(u), u.getId());
            }

            return items;
        }

        private static String getUserDisplayName(User user) {
            StringBuilder sb = new StringBuilder(user.getDisplayName());
            if (ClaimConfig.getSetting(ClaimConfig::isEmailDisplayedForAssigneesList, false)) {
                Mailer.UserProperty mailProperty = user.getProperty(Mailer.UserProperty.class);
                if (mailProperty != null && mailProperty.getEmailAddress() != null) {
                    sb.append(String.format(" (%s)", mailProperty.getEmailAddress()));
                }
            }
            return sb.toString();
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public ListBoxModel doFillErrorsItems(@AncestorInPath Run run) throws Exception {
            Jenkins.get().checkPermission(Jenkins.READ);

            ListBoxModel items = new ListBoxModel();
            if (ClaimBuildFailureAnalyzer.isBFAEnabled()) {
                LinkedList<String> list = ClaimBuildFailureAnalyzer.getDropdownList();
                AbstractClaimBuildAction action = run.getAction(AbstractClaimBuildAction.class);
                if (action == null || action.getBfaClaimer() == null || !action.isClaimed()) {
                    items.add("---None---", ClaimBuildFailureAnalyzer.DEFAULT_ERROR);
                    for (String cause : list) {
                        items.add(cause, cause);
                    }
                } else {
                    ClaimBuildFailureAnalyzer bfaClaimer = action.getBfaClaimer();
                    if (!bfaClaimer.isDefaultError()) {
                        items.add(bfaClaimer.getError(), bfaClaimer.getError());
                    }
                    items.add("---None---", ClaimBuildFailureAnalyzer.DEFAULT_ERROR);
                    for (String cause : list) {
                        if (!cause.equals(bfaClaimer.getError())) {
                            items.add(cause, cause);
                        }
                    }
                }
            }
            return items;
        }
    }

    private static Comparator<? super User> getComparator() {
        if (ClaimConfig.getSetting(ClaimConfig::isSortUsersByFullName, false)) {
            return fullNameComparator;
        } else {
            return idComparator;
        }
    }
}
