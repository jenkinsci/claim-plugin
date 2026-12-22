package hudson.plugins.claim;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import hudson.Extension;
import hudson.model.Descriptor;
import jenkins.model.GlobalConfiguration;
import net.sf.json.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.plugins.scriptsecurity.sandbox.groovy.SecureGroovyScript;
import org.jenkinsci.plugins.scriptsecurity.scripts.ApprovalContext;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.StaplerRequest2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

@Extension
public final class ClaimConfig extends GlobalConfiguration {

    private static final String GROOVY_SCRIPT_KEY = "hudson.plugins.claim.ClaimConfig.groovyTrigger";

    /**
     * Default value of {@link #isStickyByDefault()}.
     */
    static final boolean DEFAULT_STICKY = true;

    /**
     * Default value of {@link #isPropagateToFollowingBuildsByDefault()}.
     */
    static final boolean DEFAULT_PROPAGATE_TO_FOLLOWING_BUILDS = false;

    @SuppressFBWarnings(
            value = {"NP_NONNULL_FIELD_NOT_INITIALIZED_IN_CONSTRUCTOR", "RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE"},
            justification = "groovyTrigger is initialized in setGroovyTrigger")
    public ClaimConfig() {
        load();
        if (groovyTrigger == null) {
            try {
                setGroovyTrigger(new SecureGroovyScript("", true, null), false);
            } catch (Descriptor.FormException e) {
                throw new IllegalStateException(
                        "This should never occur as sandbox is set to true, and the exception is thrown only if it is false.");
            }
        }
    }

    /**
     * Whether we want to send emails to the assignee when items are claimed/assigned.
     */
    private boolean sendEmails;

    /**
     * Whether we want to send emails to the assignee of sticky items failing again.
     */
    private boolean sendEmailsForStickyFailures;

    /**
     * Default global value for the stickiness of the build claims.
     */
    private boolean stickyByDefault = DEFAULT_STICKY;

    /**
     * Default global value for the propagation to following builds of the claims.
     */
    private boolean propagateToFollowingBuildsByDefault = DEFAULT_PROPAGATE_TO_FOLLOWING_BUILDS;

    /**
     * Sort users by full name.
     */
    private boolean sortUsersByFullName;

    /**
     * Display email address for assignees when claiming.
     */
    private boolean emailDisplayedForAssigneesList;

    /**
     * When enabled users can configure their email notification preferences
     */
    private boolean allowUsersToConfigureEmailPreferences;

    /**
     * When enabled, only the users involved in a claim (assignee and claimer) and the job owners can take over,
     * reassign or drop it.
     */
    private boolean protectExistingClaims;

    /**
     * When enabled together with {@link #protectExistingClaims}, anyone can edit the reason of a claim.
     */
    private boolean protectedClaimsReasonEditable;

    /**
     * When enabled, users can only claim for themselves (job owners excepted, unless
     * {@link #selfClaimOnlyIncludesOwners} is enabled).
     */
    private boolean selfClaimOnly;

    /**
     * When enabled together with {@link #selfClaimOnly}, job owners can also only claim for themselves.
     */
    private boolean selfClaimOnlyIncludesOwners;

    /**
     * When enabled, claims can only be assigned to users who can read the job.
     */
    private boolean assigneesMustReadJob;

    /**
     * Groovy script to be run when a claim is changed.
     */
    @Deprecated
    private transient String groovyScript;

    @NonNull
    private SecureGroovyScript groovyTrigger;

    /**
     * Webhooks notified when a test or build is claimed or unclaimed.
     */
    private List<ClaimWebhook> webhooks = new ArrayList<>();

    /**
     * This human readable name is used in the configuration screen.
     */
    @NonNull
    public String getDisplayName() {
        return "Claim";
    }

    @Override
    public boolean configure(StaplerRequest2 req, JSONObject formData) throws FormException {

        // To persist global configuration information,
        // set that to properties and call save().
        sendEmails = formData.getBoolean("sendEmails");
        sendEmailsForStickyFailures = formData.getBoolean("sendEmailsForStickyFailures");
        stickyByDefault = formData.getBoolean("stickyByDefault");
        propagateToFollowingBuildsByDefault = formData.getBoolean("propagateToFollowingBuildsByDefault");
        sortUsersByFullName = formData.getBoolean("sortUsersByFullName");
        emailDisplayedForAssigneesList = formData.getBoolean("emailDisplayedForAssigneesList");
        allowUsersToConfigureEmailPreferences = formData.getBoolean("allowUsersToConfigureEmailPreferences");
        protectExistingClaims = formData.optBoolean("protectExistingClaims");
        protectedClaimsReasonEditable = formData.optBoolean("protectedClaimsReasonEditable");
        selfClaimOnly = formData.optBoolean("selfClaimOnly");
        selfClaimOnlyIncludesOwners = formData.optBoolean("selfClaimOnlyIncludesOwners");
        assigneesMustReadJob = formData.optBoolean("assigneesMustReadJob");
        setGroovyTrigger(req.bindJSON(SecureGroovyScript.class, formData.getJSONObject("groovyTrigger")));
        // Bound explicitly (not only via the @DataBoundSetter): when the last webhook is removed in the UI the
        // "webhooks" key is absent from the submitted JSON, so the setter would not be invoked and the old list kept.
        if (formData.has("webhooks")) {
            setWebhooks(req.bindJSONToList(ClaimWebhook.class, formData.get("webhooks")));
        } else {
            setWebhooks(Collections.emptyList());
        }
        save();
        return super.configure(req, formData);
    }

    /**
     * This method returns true if the global configuration says we should send mails on initial claims.
     * @return true if configuration is that we send emails for initial claims, false otherwise
     */
    public boolean getSendEmails() {
        return sendEmails;
    }

    /**
     * Set whether we should send emails for initial claims.
     * @param val the setting to use
     */
    public void setSendEmails(boolean val) {
        sendEmails = val;
    }

    /**
     * This method returns true if the global configuration says we should send mails on build sticky failures.
     * @return true if configuration is that we send emails for sticky failures, false otherwise
     */
    public boolean getSendEmailsForStickyFailures() {
        return sendEmailsForStickyFailures;
    }

    /**
     * Set whether we should send emails for sticky failures.
     * @param val the setting to use
     */
    public void setSendEmailsForStickyFailures(boolean val) {
        sendEmailsForStickyFailures = val;
    }

    /**
     * Returns true if the claims should be sticky by default, false otherwise.
     *
     * @return true to make claims sticky by default, else false.
     */
    public boolean isStickyByDefault() {
        return stickyByDefault;
    }

    /**
     * Sets the default stickiness behaviour for build claims.
     *
     * @param stickyByDefault
     *            the default stickiness value.
     */
    public void setStickyByDefault(boolean stickyByDefault) {
        this.stickyByDefault = stickyByDefault;
    }

    /**
     * Returns true if the claims should be propagated to following builds by default, false otherwise.
     *
     * @return true to make claims propagated to following builds by default, else false.
     */
    public boolean isPropagateToFollowingBuildsByDefault() {
        return propagateToFollowingBuildsByDefault;
    }

    /**
     * Sets the default following builds propagation behaviour for claims.
     *
     * @param propagateToFollowingBuildsByDefault the default following build propagation value.
     */
    public void setPropagateToFollowingBuildsByDefault(boolean propagateToFollowingBuildsByDefault) {
        this.propagateToFollowingBuildsByDefault = propagateToFollowingBuildsByDefault;
    }

    /**
     * Returns true if the users should be sorted by full name instead of ids.
     *
     * @return true to make users sorted by full name, else false.
     */
    public boolean isSortUsersByFullName() {
        return sortUsersByFullName;
    }

    /**
     * Sets the user sort method.
     *
     * @param sortUsersByFullName
     *            true to make users sorted by full name, else false.
     */
    public void setSortUsersByFullName(boolean sortUsersByFullName) {
        this.sortUsersByFullName = sortUsersByFullName;
    }

    /**
     * Returns true if the email should be displayed in the assignee list when claiming.
     *
     * @return true to display email address, else false.
     */
    public boolean isEmailDisplayedForAssigneesList() {
        return emailDisplayedForAssigneesList;
    }

    /**
     * Sets the email display option for assignees list when claiming.
     *
     * @param emailDisplayedForAssigneesList true to display email address, else false.
     */
    public void setEmailDisplayedForAssigneesList(boolean emailDisplayedForAssigneesList) {
        this.emailDisplayedForAssigneesList = emailDisplayedForAssigneesList;
    }

    public boolean isAllowUsersToConfigureEmailPreferences() {
        return allowUsersToConfigureEmailPreferences;
    }

    public void setAllowUsersToConfigureEmailPreferences(boolean allowUsersToConfigureEmailPreferences) {
        this.allowUsersToConfigureEmailPreferences = allowUsersToConfigureEmailPreferences;
    }

    /**
     * Returns true if only the users involved in a claim and the job owners can change it.
     * @return true if existing claims are protected
     */
    public boolean isProtectExistingClaims() {
        return protectExistingClaims;
    }

    /**
     * Sets whether only the users involved in a claim and the job owners can change it.
     * @param protectExistingClaims true to protect existing claims
     */
    @DataBoundSetter
    public void setProtectExistingClaims(boolean protectExistingClaims) {
        this.protectExistingClaims = protectExistingClaims;
    }

    /**
     * Returns true if anyone can edit the reason of a protected claim.
     * @return true if the reason of protected claims can be edited by anyone
     */
    public boolean isProtectedClaimsReasonEditable() {
        return protectedClaimsReasonEditable;
    }

    /**
     * Sets whether anyone can edit the reason of a protected claim.
     * @param protectedClaimsReasonEditable true to let anyone edit the reason
     */
    @DataBoundSetter
    public void setProtectedClaimsReasonEditable(boolean protectedClaimsReasonEditable) {
        this.protectedClaimsReasonEditable = protectedClaimsReasonEditable;
    }

    /**
     * Returns true if users can only claim for themselves.
     * @return true if users can only claim for themselves
     */
    public boolean isSelfClaimOnly() {
        return selfClaimOnly;
    }

    /**
     * Sets whether users can only claim for themselves.
     * @param selfClaimOnly true to let users claim only for themselves
     */
    @DataBoundSetter
    public void setSelfClaimOnly(boolean selfClaimOnly) {
        this.selfClaimOnly = selfClaimOnly;
    }

    /**
     * Returns true if job owners can also only claim for themselves.
     * @return true if the self claim restriction also applies to job owners
     */
    public boolean isSelfClaimOnlyIncludesOwners() {
        return selfClaimOnlyIncludesOwners;
    }

    /**
     * Sets whether job owners can also only claim for themselves.
     * @param selfClaimOnlyIncludesOwners true to apply the self claim restriction to job owners
     */
    @DataBoundSetter
    public void setSelfClaimOnlyIncludesOwners(boolean selfClaimOnlyIncludesOwners) {
        this.selfClaimOnlyIncludesOwners = selfClaimOnlyIncludesOwners;
    }

    /**
     * Returns true if claims can only be assigned to users who can read the job.
     * @return true if assignees must be able to read the job
     */
    public boolean isAssigneesMustReadJob() {
        return assigneesMustReadJob;
    }

    /**
     * Sets whether claims can only be assigned to users who can read the job.
     * @param assigneesMustReadJob true to require assignees to be able to read the job
     */
    @DataBoundSetter
    public void setAssigneesMustReadJob(boolean assigneesMustReadJob) {
        this.assigneesMustReadJob = assigneesMustReadJob;
    }

    @NonNull
    public List<ClaimWebhook> getWebhooks() {
        return webhooks == null ? Collections.emptyList() : Collections.unmodifiableList(webhooks);
    }

    @DataBoundSetter
    public void setWebhooks(List<ClaimWebhook> webhooks) {
        this.webhooks = webhooks == null ? new ArrayList<>() : new ArrayList<>(webhooks);
    }

    @NonNull
    public SecureGroovyScript getGroovyTrigger() {
        return groovyTrigger;
    }

    void setGroovyTrigger(@NonNull SecureGroovyScript groovyTrigger) {
        this.setGroovyTrigger(groovyTrigger, true);
    }

    private void setGroovyTrigger(@NonNull SecureGroovyScript trigger, boolean withCurrentUser) {
        ApprovalContext approvalContext = ApprovalContext.create().withKey(GROOVY_SCRIPT_KEY);
        if (withCurrentUser) {
            approvalContext = approvalContext.withCurrentUser();
        }
        this.groovyTrigger = trigger.configuring(approvalContext);
    }

    public boolean hasGroovyTrigger() {
        return StringUtils.isNotEmpty(groovyTrigger.getScript());
    }

    /**
     * Gets the current claim configuration.
     * @return the global claim configuration
     */
    @CheckForNull
    public static ClaimConfig get() {
        return GlobalConfiguration.all().get(ClaimConfig.class);
    }

    /**
     * Reads a boolean setting of the current claim configuration, which can be missing, for instance while Jenkins
     * is starting or reloading its extensions (JENKINS-69664).
     * @param setting the setting to read
     * @param whenMissing the value to return when the configuration is not available
     * @return the setting value, or {@code whenMissing} if the configuration is not available
     */
    static boolean getSetting(@NonNull Predicate<ClaimConfig> setting, boolean whenMissing) {
        ClaimConfig config = get();
        return config == null ? whenMissing : setting.test(config);
    }

    @SuppressWarnings("deprecation")
    @SuppressFBWarnings(
            value = {"RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE"},
            justification = "during migration, field can be null")
    private Object readResolve() {
        // JENKINS-43811 migration logic
        String script;
        if (groovyTrigger == null) {
            if (groovyScript != null) {
                script = groovyScript;
            } else {
                script = "";
            }
            try {
                setGroovyTrigger(new SecureGroovyScript(script, true, null), false);
            } catch (Descriptor.FormException e) {
                throw new IllegalStateException(
                        "This should never occur as sandbox is set to true, and the exception is thrown only if it is false.");
            }
        }
        return this;
    }
}
