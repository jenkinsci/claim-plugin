package hudson.plugins.claim;

import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.Extension;
import hudson.FilePath;
import hudson.Functions;
import hudson.Launcher;
import hudson.model.*;
import hudson.tasks.junit.*;
import hudson.tasks.test.TabulatedResult;
import net.sf.json.JSONObject;
import org.kohsuke.stapler.DataBoundConstructor;

import jakarta.mail.MessagingException;
import org.kohsuke.stapler.StaplerRequest2;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.Map.Entry;
import java.util.logging.Level;
import java.util.logging.Logger;

public class ClaimTestDataPublisher extends TestDataPublisher {

    private static final Logger LOGGER = Logger.getLogger("claim-plugin");
    private boolean displayClaimActionsInTestResultsTable;

    @DataBoundConstructor
    public ClaimTestDataPublisher(boolean displayClaimActionsInTestResultsTable) {
        // nothing to do
        this.displayClaimActionsInTestResultsTable = displayClaimActionsInTestResultsTable;
    }

    public boolean isDisplayClaimActionsInTestResultsTable() {
        return displayClaimActionsInTestResultsTable;
    }

    public void setDisplayClaimActionsInTestResultsTable(boolean displayClaimActionsInTestResultsTable) {
        this.displayClaimActionsInTestResultsTable = displayClaimActionsInTestResultsTable;
    }

    @Override
    public Data contributeTestData(Run<?, ?> run, @NonNull FilePath workspace, Launcher launcher,
                                   TaskListener listener, TestResult testResult)
            throws IOException, InterruptedException {
        Data data = new Data(run, displayClaimActionsInTestResultsTable);

        Map<User, List<CaseResult>> claimedFailuresByUser = new HashMap<>();
        for (CaseResult result: testResult.getFailedTests()) {
            CaseResult previous = result.getPreviousResult();
            if (previous != null) {
                ClaimTestAction previousAction = previous.getTestAction(ClaimTestAction.class);
                if (previousAction != null && previousAction.isClaimed() && previousAction.isSticky()) {
                    ClaimTestAction action = new ClaimTestAction(data, result.getId());
                    if (previousAction.copyTo(action)) {
                        data.addClaim(result.getId(), action);
                        User user = action.getUserFromId(action.getClaimedBy());
                        putAsListElement(claimedFailuresByUser, user, result);
                    }
                }
            }
        }

        sendEmailsForStickyFailuresIfPresent(run, testResult, claimedFailuresByUser);

        return data;
    }

    private <K, V> void putAsListElement(Map<K, List<V>> map, K key, V value) {
        List<V> list = map.get(key);
        if (list == null) {
            list = new ArrayList<>();
        }
        list.add(value);
        map.put(key, list);
    }

    private void sendEmailsForStickyFailuresIfPresent(Run run, TestResult testResult,
                                                      Map<User, List<CaseResult>> claimedFailuresByUser) {
        try {
            for (Entry<User, List<CaseResult>> entry : claimedFailuresByUser.entrySet()) {
                String url = Functions.joinPath(run.getUrl(), testResult.getParentAction().getUrlName());
                ClaimEmailer.sendRepeatedTestClaimEmailIfConfigured(
                    entry.getKey(), run.toString(), url, entry.getValue()
                );
            }
        } catch (MessagingException | IOException e) {
            LOGGER.log(Level.WARNING, "Exception when sending test failure reminder email. Ignoring.", e);
        }
    }

    public static final class Data extends TestResultAction.Data implements Saveable {

        private Map<String, ClaimTestAction> claims = new HashMap<>();

        private final Run<?, ?> build;
        private final boolean displayClaimActionsInTestResultsTable;

        /**
         * The claim data of each loaded build, so that the claims report can tell whether a build has any claimed
         * test without loading its test results from disk (see #514). A build is only listed while it is in
         * memory: the {@link Run} key is weak and the {@link Data} values are weak, as a {@link Data} refers to its
         * build.
         */
        private static final Map<Run<?, ?>, List<WeakReference<Data>>> LOADED =
                Collections.synchronizedMap(new WeakHashMap<>());

        public Data(Run<?, ?> build, boolean displayClaimActionsInTestResultsTable) {
            this.build = build;
            this.displayClaimActionsInTestResultsTable = displayClaimActionsInTestResultsTable;
            register();
        }

        /**
         * Called by XStream when the data is read from the build.xml of its build.
         */
        private Object readResolve() {
            if (claims == null) {
                claims = new HashMap<>();
            }
            register();
            return this;
        }

        private void register() {
            if (build != null) {
                LOADED.computeIfAbsent(build, r -> new ArrayList<>()).add(new WeakReference<>(this));
            }
        }

        /**
         * Tells whether some failed test of a build may be claimed, without loading the build's test results.
         *
         * @param run a build
         * @return {@code false} when the claim data of the build is known and has no active claim, {@code true}
         *     otherwise (some test is claimed, or the build has no known claim data)
         */
        static boolean mayHaveClaimedTests(Run<?, ?> run) {
            List<Data> dataList = new ArrayList<>();
            synchronized (LOADED) {
                List<WeakReference<Data>> refs = LOADED.get(run);
                if (refs != null) {
                    for (WeakReference<Data> ref : refs) {
                        Data data = ref.get();
                        if (data != null) {
                            dataList.add(data);
                        }
                    }
                }
            }
            if (dataList.isEmpty()) {
                return true;
            }
            for (Data data : dataList) {
                if (data.hasActiveClaim()) {
                    return true;
                }
            }
            return false;
        }

        private synchronized boolean hasActiveClaim() {
            for (ClaimTestAction action : claims.values()) {
                if (action.isClaimed()) {
                    return true;
                }
            }
            return false;
        }

        public boolean isDisplayClaimActionsInTestResultsTable() {
            return displayClaimActionsInTestResultsTable;
        }

        public String getUrl() {
            return build.getUrl();
        }

        public Run<?, ?> getBuild() {
            return build;
        }

        @Override
        public List<? extends TestAction> getTestAction(
                @SuppressWarnings("deprecation") hudson.tasks.junit.TestObject testObject) {
            final String prefix = "junit";
            String id = testObject.getId();
            ClaimTestAction result = claims.get(id);

            // In Hudson 1.347 or so, IDs changed, and a junit/ prefix was added.
            // Attempt to fix this backward-incompatibility
            if (result == null && id.startsWith(prefix)) {
                result = claims.get(id.substring(prefix.length()));
            }

            if (result != null) {
                return Collections.singletonList(result);
            }

            if (testObject instanceof CaseResult) {
                CaseResult cr = (CaseResult) testObject;
                if (!cr.isPassed() && !cr.isSkipped()) {
                    return Collections.singletonList(new ClaimTestAction(this, id));
                } else {
                    return Collections.singletonList(new LabelTestAction(this));
                }
            }
            if (testObject instanceof TestResult || testObject instanceof ClassResult || testObject instanceof PackageResult){
                return Collections.singletonList(new LabelTestAction(this));
            }

            return Collections.emptyList();
        }

        public void save() throws IOException {
            build.save();
        }

        public synchronized void addClaim(String testObjectId, ClaimTestAction claim) {
            claims.put(testObjectId, claim);
        }

    }

    @Extension
    @SuppressWarnings("unused")
    public static class DescriptorImpl extends Descriptor<TestDataPublisher> {

        @NonNull
        @Override
        public String getDisplayName() {
            return Messages.ClaimTestDataPublisher_DisplayName();
        }
    }
}
