package hudson.plugins.claim;

import groovy.lang.Binding;
import hudson.model.*;
import hudson.security.ACL;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.plugins.scriptsecurity.sandbox.groovy.SecureGroovyScript;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.DoNotUse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.bind.JavaScriptMethod;
import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.export.ExportedBean;
import org.kohsuke.stapler.verb.POST;

import jakarta.mail.MessagingException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Date;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

@ExportedBean(defaultVisibility = 2)
public abstract class AbstractClaimBuildAction<T extends Saveable>
        extends DescribableTestAction
        implements BuildBadgeAction, ProminentProjectAction {

    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = Logger.getLogger("claim-plugin");

    private boolean claimed;
    private String claimedBy;
    private String assignedBy;
    private Date claimDate;
    private boolean transientClaim = !ClaimConfig.getSetting(ClaimConfig::isStickyByDefault, ClaimConfig.DEFAULT_STICKY);
    private ClaimBuildFailureAnalyzer bfaClaimer = null;
    private String reason;

    protected abstract T getOwner();

    AbstractClaimBuildAction() {
    }

    // jelly
    public final CommonMessagesProvider getMessageProvider() {
        return CommonMessagesProvider.build(this);
    }

    public final ClaimBuildFailureAnalyzer getBfaClaimer() {
        return bfaClaimer;
    }

    public final String getIconFileName() {
        return null;
    }

    public final String getUrlName() {
        return "claim";
    }

    abstract String getUrl();

    // jelly
    @POST
    public final void doClaim(StaplerRequest2 req, StaplerResponse2 resp)
            throws Exception {
        Jenkins.get().checkPermission(Jenkins.READ);
        JSONObject form = req.getSubmittedForm();

        User currentUser = getCurrentUser();
        User claimedUser = currentUser; // Default to self-assignment
        // the assignee field is not displayed when users can only claim for themselves
        String assignee = form.optString("assignee", "");

        if (!StringUtils.isEmpty(assignee)  && !claimedUser.getId().equals(assignee)) {
            // Validate the specified assignee.
            User resolvedAssignee = getUserFromId(assignee, false);
            if (resolvedAssignee == null) {
                LOGGER.log(Level.WARNING, "Invalid username specified for assignment: {0}", assignee);
                resp.forwardToPreviousPage(req);
                return;
            }
            claimedUser = resolvedAssignee;
        }
        String reasonProvided = form.getString("reason");
        if (StringUtils.isEmpty(reasonProvided)) {
            reasonProvided = null;
        }
        boolean sticky = form.getBoolean("sticky");
        boolean propagated = form.getBoolean("propagateToFollowingBuilds");

        // checked before any change, notification or script evaluation
        ClaimPolicy.Decision decision = ClaimPolicy.decideClaim(ClaimPolicy.Settings.current(), getClaimState(),
                currentUser.getId(), new ClaimPolicy.ClaimRequest(claimedUser.getId(), reasonProvided, sticky,
                        propagated), getCurrentAccess());
        if (!decision.isAllowed()) {
            throw HttpResponses.errorWithoutStack(HttpServletResponse.SC_FORBIDDEN, decision.getMessage());
        }
        if (decision.isNoChange()) {
            // the form was submitted again without modification: the claim is left as it is
            resp.forwardToPreviousPage(req);
            return;
        }
        if (decision.isReasonOnly()) {
            editReason(reasonProvided);
            this.getOwner().save();
            evalGroovyScript();
            resp.forwardToPreviousPage(req);
            return;
        }

        // the failure cause is only submitted by the forms displaying it
        if (ClaimBuildFailureAnalyzer.isBFAEnabled() && form.has("errors")) {
            String error = form.getString("errors");
            bfaClaimer = new ClaimBuildFailureAnalyzer(error);
            if (getOwner() instanceof Run) {
                Run run = (Run) getOwner();
                if (!bfaClaimer.isDefaultError()) {
                    try {
                        bfaClaimer.createFailAction(run);
                    } catch (IndexOutOfBoundsException e) {
                        LOGGER.log(Level.WARNING, "No FailureCauseBuildAction detected for this build");
                        resp.forwardToPreviousPage(req);
                        return;
                    }
                } else {
                    bfaClaimer.removeFailAction(run);
                }
            }
        }

        claim(claimedUser, reasonProvided, currentUser, new Date(), sticky, propagated, true);
        this.getOwner().save();

        evalGroovyScript();
        resp.forwardToPreviousPage(req);
    }

    /**
     * Updates only the reason of the current claim, keeping its assignee, claimer, date and stickiness.
     * @param providedReason the new reason
     */
    private void editReason(String providedReason) {
        this.reason = providedReason;
        User assignee = getUserFromId(claimedBy, false);
        User claimer = getUserFromId(assignedBy, false);
        ClaimWebhookNotifier.notify(ClaimWebhook.ClaimEvent.CLAIMED, this, assignee, claimer,
                providedReason, isSticky(), false);
    }

    private static User getCurrentUser() {
        Authentication authentication = Jenkins.getAuthentication2();
        return User.get2(authentication);
    }

    /**
     * Claims a {@link Saveable}, and optionally notifies of the claim.
     * @param claimedByUser claiming user
     * @param providedReason reason for the claim
     * @param assignedByUser assigner user
     * @param date date of the claim
     * @param isSticky true if the claim has to be kept until resolution
     * @param isPropagated true if the claim has to be propagated to following builds
     * @param notify true if notifications have to be sent
     */
    public final void claim(User claimedByUser, String providedReason, User assignedByUser, Date date,
                            boolean isSticky, boolean isPropagated, boolean notify) {
        applyClaim(claimedByUser, providedReason, assignedByUser, date, isSticky, isPropagated);
        ClaimWebhookNotifier.notify(ClaimWebhook.ClaimEvent.CLAIMED, this, claimedByUser, assignedByUser,
                providedReason, isSticky, isPropagated);
        if (notify) {
            try {
                sendInitialClaimEmail(claimedByUser, providedReason, assignedByUser);
            } catch (IOException | MessagingException e) {
                LOGGER.log(Level.WARNING, "Exception encountered sending assignment email: " + e.getMessage());
            } catch (InterruptedException e) {
                LOGGER.log(Level.WARNING, "Interrupted when sending assignment email", e);
            }
        }
    }

    /**
     * Sends an initial claim email.
     * @param claimedByUser the claiming user
     * @param providedReason reason for the claim
     * @param assignedByUser the assigner user
     * @throws MessagingException if there has been some problem with sending the email
     * @throws IOException if there is an IO problem when sending the mail
     * @throws InterruptedException if the send operation is interrupted
     */
    protected abstract void sendInitialClaimEmail(User claimedByUser, String providedReason, User assignedByUser)
            throws MessagingException, IOException, InterruptedException;

    /**
     * Applies the claim data to the {@link AbstractClaimBuildAction}.
     * @param claimedByUser the claiming user
     * @param providedReason reason for the claim
     * @param assignedByUser the assigner user
     * @param date date of the claim
     * @param isSticky true if the claim has to be kept until resolution
     * @param isPropagated true if the claim has to be propagated to following builds
     */
    protected void applyClaim(@NonNull User claimedByUser, String providedReason, @NonNull User assignedByUser, Date date,
                              boolean isSticky, boolean isPropagated) {
        this.claimed = true;
        this.claimedBy = claimedByUser.getId();
        this.reason = providedReason;
        this.transientClaim = !isSticky;
        this.claimDate = date;
        this.assignedBy = assignedByUser.getId();
        if (isPropagated) {
            getNextAction().ifPresent(action -> {
                if (!action.isClaimed()) {
                    action.applyClaim(claimedByUser, providedReason, assignedByUser, date, isSticky, true);
                    try {
                        action.getOwner().save();
                    } catch (IOException e) {
                        // ignore
                    }
                }
            });
        }
    }

    protected abstract Optional<AbstractClaimBuildAction> getNextAction();

    // jelly
    @POST
    public final void doUnclaim(StaplerRequest2 req, StaplerResponse2 resp)
            throws ServletException, IOException {
        Jenkins.get().checkPermission(Jenkins.READ);

        if (!isClaimed()) {
            // nothing to drop
            resp.forwardToPreviousPage(req);
            return;
        }

        // checked before any change, notification or script evaluation
        User currentUser = getCurrentUser();
        ClaimPolicy.Decision decision = ClaimPolicy.decideDrop(ClaimPolicy.Settings.current(), getClaimState(),
                currentUser == null ? null : currentUser.getId(), getCurrentAccess());
        if (!decision.isAllowed()) {
            throw HttpResponses.errorWithoutStack(HttpServletResponse.SC_FORBIDDEN, decision.getMessage());
        }

        unclaim(false);

        if (ClaimBuildFailureAnalyzer.isBFAEnabled() && bfaClaimer != null) {
            bfaClaimer.removeFailAction((Run) getOwner());
        }
        getOwner().save();
        evalGroovyScript();
        resp.forwardToPreviousPage(req);
    }

    /**
     * Unclaims a {@link Saveable}, and optionally notifies of the unclaim.
     * @param notify true if notifications have to be sent
     */
    public final void unclaim(boolean notify) {
        //TODO actually notify by email; webhooks are always notified
        boolean wasClaimed = isClaimed();
        User previousClaimant = claimedBy == null ? null : getUserFromId(claimedBy, false);
        String previousReason = reason;
        boolean wasSticky = isSticky();
        applyUnclaim();
        if (wasClaimed) {
            ClaimWebhookNotifier.notify(ClaimWebhook.ClaimEvent.UNCLAIMED, this, previousClaimant, getCurrentUser(),
                    previousReason, wasSticky, false);
        }
    }

    /**
     * Removes the claim data to the {@link AbstractClaimBuildAction}.
     */
    protected void applyUnclaim() {
        this.claimed = false;
        this.claimedBy = null;
        this.transientClaim = false;
        this.claimDate = null;
        this.assignedBy = null;
        // we remember the reason to show it if someone reclaims this build.
    }

    @Exported
    public final String getClaimedBy() {
        return claimedBy;
    }

    @Exported
    public final String getAssignedBy() {
        return assignedBy;
    }

    // used by groovy scripts ?
    public final String getClaimedByName() {
        User user = getUserFromId(claimedBy, false);
        if (user != null) {
            return user.getDisplayName();
        } else {
            return claimedBy;
        }
    }

    // used by groovy scripts ?
    public final String getAssignedByName() {
        User user = getUserFromId(assignedBy, false);
        if (user != null) {
            return user.getDisplayName();
        } else {
            return assignedBy;
        }
    }

    // used by groovy scripts ?
    public final void setClaimedBy(String claimedBy) {
        this.claimedBy = claimedBy;
    }

    // used by groovy scripts ?
    public final void setAssignedBy(String assignedBy) {
        this.assignedBy = assignedBy;
    }

    @Exported
    public final boolean isClaimed() {
        return claimed;
    }

    /**
     * Claim a new {@link Saveable} with the same settings as this one.
     * @param other the source data
     * @return true if claim has been copied, false otherwise
     */
    protected boolean copyTo(AbstractClaimBuildAction<T> other) {
        User claimedBy = getUserFromId(getClaimedBy(), false);
        if (claimedBy == null)
        {
            return false;
        }
        User assignedBy = getUserFromId(getAssignedBy(), false);
        if (assignedBy == null)
        {
            assignedBy = User.getUnknown();
        }
        other.applyClaim(claimedBy, getReason(), assignedBy, getClaimDate(), isSticky(), false);
        return true;
    }

    public final boolean isClaimedByMe() {
        User currentUser = getCurrentUser();
        if (currentUser != null && currentUser.getId() != null) {
            return currentUser.getId().equals(claimedBy);
        }
        return false;
    }

    // jelly
    public final boolean canReassign() {
        if (isUserAnonymous() || !isClaimed()) {
            return false;
        }
        ClaimPolicy.Action action = isClaimedByMe() ? ClaimPolicy.Action.CLAIM_FOR_OTHER
                : ClaimPolicy.Action.REASSIGN;
        return decideForCurrentUser(action).isAllowed();
    }

    // jelly
    public final boolean canClaim() {
        if (isUserAnonymous() || isClaimedByMe()) {
            return false;
        }
        ClaimPolicy.Action action = isClaimed() ? ClaimPolicy.Action.TAKE_OVER : ClaimPolicy.Action.NEW_CLAIM;
        return decideForCurrentUser(action).isAllowed();
    }

    // jelly
    public final boolean canRelease() {
        if (isUserAnonymous() || !isClaimed()) {
            return false;
        }
        if (isClaimedByMe()) {
            return true;
        }
        // when claims are protected, the user who made the claim and the job owners can also drop it
        return ClaimPolicy.Settings.current().protectExistingClaims()
                && decideForCurrentUser(ClaimPolicy.Action.DROP).isAllowed();
    }

    /**
     * Whether the current user can only edit the reason of the claim (and not choose its assignee).
     * @return true if the dedicated reason form has to be offered
     */
    // jelly
    public final boolean canEditReason() {
        if (isUserAnonymous() || !isClaimed() || isClaimedByMe()) {
            return false;
        }
        return decideForCurrentUser(ClaimPolicy.Action.REASON_EDIT).isReasonOnly();
    }

    /**
     * Whether the current user can only claim for themselves, in which case the assignee is not displayed.
     * @return true if the current user can only claim for themselves
     */
    // jelly
    public final boolean isSelfClaimOnlyApplicable() {
        return ClaimPolicy.isSelfClaimOnlyApplicable(ClaimPolicy.Settings.current(), getCurrentAccess());
    }

    /**
     * Whether a notice explaining who can change the claim has to be displayed to the current user.
     * @return true if the claim is protected against the current user
     */
    // jelly
    public final boolean isRestrictionNoticeDisplayed() {
        if (isUserAnonymous()) {
            return false;
        }
        User currentUser = getCurrentUser();
        return ClaimPolicy.isProtectedAgainst(ClaimPolicy.Settings.current(), getClaimState(),
                currentUser == null ? null : currentUser.getId(), getCurrentAccess());
    }

    /**
     * Text explaining who can change the claim.
     * @return the localized text
     */
    // jelly
    public final String getRestrictionNotice() {
        String assignee = getClaimedByName();
        String claimer = getAssignedByName();
        if (claimer == null || ClaimPolicy.sameUser(claimedBy, assignedBy)) {
            return Messages.ClaimPolicy_Notice_Single(assignee);
        }
        return Messages.ClaimPolicy_Notice(assignee, claimer);
    }

    private ClaimPolicy.Decision decideForCurrentUser(ClaimPolicy.Action action) {
        User currentUser = getCurrentUser();
        return ClaimPolicy.decide(action, ClaimPolicy.Settings.current(), getClaimState(),
                currentUser == null ? null : currentUser.getId(), null, getCurrentAccess());
    }

    /**
     * Snapshot of the claim, used to decide on changes.
     * @return the current claim state
     */
    final ClaimPolicy.ClaimState getClaimState() {
        return new ClaimPolicy.ClaimState(claimed, claimedBy, assignedBy, isSticky(), reason);
    }

    private ClaimPolicy.Access getCurrentAccess() {
        return ClaimPolicy.currentAccess(getOwningJob());
    }

    /**
     * Gets the job owning the claimed item.
     * @return the job, or null if it cannot be determined
     */
    @CheckForNull
    final Job<?, ?> getOwningJob() {
        T owner = getOwner();
        if (owner instanceof Run<?, ?> run) {
            return run.getParent();
        }
        return null;
    }

    protected final boolean isUserAnonymous() {
        return ACL.isAnonymous2(Jenkins.getAuthentication2());
    }

    @Exported
    public final String getReason() {
        return reason;
    }

    @JavaScriptMethod
    public final String getReason(String error) throws Exception {
        final String defaultValue = "";
        if (!ClaimBuildFailureAnalyzer.isBFAEnabled()) {
            return defaultValue;
        }
        if (error == null || ClaimBuildFailureAnalyzer.DEFAULT_ERROR.equals(error)) {
            return defaultValue;
        }
        return ClaimBuildFailureAnalyzer.getFillReasonMap().getOrDefault(error, defaultValue);
    }

    // used by groovy scripts ?
    public final void setReason(String reason) {
        this.reason = reason;
    }

    /**
     * One-line plain text telling who claimed this and why, for tooltips and screen readers.
     * Not HTML: callers escape it as any other attribute value.
     *
     * @return for example "Claimed by Alice: flaky on Windows", or "Claimed by you" without a reason
     */
    // jelly
    public final String getBadgeDescription() {
        String description = unescapeXml(getMessageProvider().getShortClaimDescription());
        return hasReason() ? Messages.CommonMessages_Badge_WithReason(description, reason) : description;
    }

    /** Reverses the escaping that {@link CommonMessagesProvider} applies to the user names it inserts. */
    private static String unescapeXml(String text) {
        return text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    // jelly
    public final boolean hasReason() {
        return !StringUtils.isEmpty(reason);
    }

    // used by groovy scripts ?
    public final boolean isTransientClaim() {
        return transientClaim;
    }

    // used by groovy scripts ?
    public final void setTransientClaim(boolean transientClaim) {
        this.transientClaim = transientClaim;
    }

    // used by groovy scripts ?
    public final boolean isSticky() {
        return !transientClaim;
    }

    // used by groovy scripts ?
    public final void setSticky(boolean sticky) {
        this.transientClaim = !sticky;
    }

    @Restricted(DoNotUse.class)
    @SuppressWarnings("unused")
    // groovy
    public final boolean isPropagateToFollowingBuildsByDefault() {
        return ClaimConfig.getSetting(ClaimConfig::isPropagateToFollowingBuildsByDefault,
                ClaimConfig.DEFAULT_PROPAGATE_TO_FOLLOWING_BUILDS);
    }

    // used by groovy scripts ?
    public final String getError() {
        if (bfaClaimer == null) {
            return null;
        }
        return bfaClaimer.getError();
    }

    // used by groovy scripts ?
    public final boolean isBFAEnabled() {
        return ClaimBuildFailureAnalyzer.isBFAEnabled();
    }

    @Exported
    public final Date getClaimDate() {
        if (this.claimDate == null) {
            return null;
        }
        return (Date) this.claimDate.clone();
    }

    // used by groovy scripts ?
    public final  boolean hasClaimDate() {
        return this.claimDate != null;
    }

    /**
     * Was the action claimed by someone to themselves?
     * @return true if the item was claimed by the user to themselves, false otherwise
     */
    // used by groovy scripts ?
    public boolean isSelfAssigned() {
        boolean ret = true;
        if (!isClaimed()) {
            ret = false;
        } else if (getClaimedBy() == null) {
            ret = false;
        } else if (!getClaimedBy().equals(getAssignedBy())) {
            ret = false;
        }
        return ret;
    }

    // jelly
    public abstract String getNoun();

    protected final void evalGroovyScript() {
        ClaimConfig config = ClaimConfig.get();
        if (config != null && config.hasGroovyTrigger()) {
            SecureGroovyScript groovyScript = config.getGroovyTrigger();
            Binding binding = new Binding();
            binding.setVariable("action", this);
            try {
                groovyScript.evaluate(Jenkins.get().getPluginManager().uberClassLoader, binding, TaskListener.NULL);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error evaluating Groovy script", e);
            }
        }
    }

    protected final User getUserFromId(String userId) {
        return getUserFromId(userId, true);
    }

    protected final User getUserFromId(String userId, boolean throwIfNotFound) {
        User resolved = User.get(userId, false, Collections.emptyMap());
        if (resolved == null && throwIfNotFound) {
            throw new UsernameNotFoundException("Unknown user: " + userId);
        }
        return resolved;
    }
}
