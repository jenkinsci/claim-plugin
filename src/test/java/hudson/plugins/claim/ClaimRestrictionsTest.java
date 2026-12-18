package hudson.plugins.claim;

import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.plugins.claim.utils.TestBuilder;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.junit.JUnitResultArchiver;
import hudson.tasks.junit.TestResultAction;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlForm;
import org.htmlunit.html.HtmlFormUtil;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.NameValuePair;
import org.jenkinsci.plugins.scriptsecurity.sandbox.groovy.SecureGroovyScript;
import org.jenkinsci.plugins.scriptsecurity.scripts.ScriptApproval;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Restrictions on who can change claims, through the web methods, the UI helpers and the assignee list.
 */
@WithJenkins
class ClaimRestrictionsTest {

    private static final String ASSIGNEE = "alice";
    private static final String CLAIMER = "bob";
    private static final String READER = "carol";
    private static final String OWNER = "olivia";
    private static final String ADMIN = "admin";
    /** Can log in, but cannot read the jobs. */
    private static final String OUTSIDER = "oscar";

    private static final int REDIRECT = HttpURLConnection.HTTP_MOVED_TEMP;
    private static final int FORBIDDEN = HttpURLConnection.HTTP_FORBIDDEN;

    private JenkinsRule j;
    private FreeStyleProject project;
    private FreeStyleBuild build;
    private FreeStyleProject testProject;
    private FreeStyleBuild testBuild;
    private Date claimDate;

    @BeforeEach
    void setUp(JenkinsRule j) throws Exception {
        this.j = j;
        java.util.logging.Logger.getLogger("org.htmlunit").setLevel(java.util.logging.Level.SEVERE);
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());

        project = j.createFreeStyleProject("x");
        project.getBuildersList().add(new TestBuilder());
        project.getPublishersList().add(new ClaimPublisher());
        build = j.buildAndAssertStatus(hudson.model.Result.FAILURE, project);

        testProject = j.createFreeStyleProject("t");
        testProject.getBuildersList().add(new FailingTestReportBuilder());
        JUnitResultArchiver archiver = new JUnitResultArchiver("report.xml");
        archiver.setTestDataPublishers(List.of(new ClaimTestDataPublisher(false)));
        testProject.getPublishersList().add(archiver);
        testBuild = j.buildAndAssertStatus(hudson.model.Result.UNSTABLE, testProject);

        MockAuthorizationStrategy strategy = new MockAuthorizationStrategy();
        strategy.grant(Jenkins.READ).everywhere().toAuthenticated();
        strategy.grant(Item.READ).onItems(project, testProject).to(ASSIGNEE, CLAIMER, READER, OWNER);
        strategy.grant(Item.CONFIGURE).onItems(project, testProject).to(OWNER);
        strategy.grant(Jenkins.ADMINISTER).everywhere().to(ADMIN);
        j.jenkins.setAuthorizationStrategy(strategy);

        for (String id : new String[] {ASSIGNEE, CLAIMER, READER, OWNER, ADMIN, OUTSIDER}) {
            User.getById(id, true);
        }
        claimDate = new Date(1_000_000L);
    }

    // ---- helpers

    private static User user(String id) {
        return User.getById(id, false);
    }

    private static ClaimConfig config() {
        return ClaimConfig.get();
    }

    private ClaimBuildAction buildAction() {
        return build.getAction(ClaimBuildAction.class);
    }

    private ClaimBuildAction givenBuildClaimed() {
        ClaimBuildAction action = buildAction();
        action.claim(user(ASSIGNEE), "reason", user(CLAIMER), claimDate, true, false, false);
        return action;
    }

    private CaseResult failedTest() {
        return testBuild.getAction(TestResultAction.class).getResult().getFailedTests().get(0);
    }

    private ClaimTestAction testAction() {
        return failedTest().getTestAction(ClaimTestAction.class);
    }

    private ClaimTestAction givenTestClaimed() {
        ClaimTestAction action = testAction();
        action.claim(user(ASSIGNEE), "reason", user(CLAIMER), claimDate, true, false, false);
        return action;
    }

    private String buildClaimUrl() {
        return build.getUrl() + "claim/";
    }

    private String testPageUrl() {
        return testBuild.getUrl() + "testReport/" + failedTest().getId().substring("junit/".length()) + "/";
    }

    private String testClaimUrl() {
        return testPageUrl() + "claim/";
    }

    private static JSONObject form(String assignee, String reason, boolean sticky, boolean propagate) {
        JSONObject json = new JSONObject();
        json.put("assignee", assignee);
        json.put("reason", reason);
        json.put("sticky", sticky);
        json.put("propagateToFollowingBuilds", propagate);
        // the Build Failure Analyzer plugin is installed in tests
        json.put("errors", ClaimBuildFailureAnalyzer.DEFAULT_ERROR);
        return json;
    }

    private static JSONObject form(String assignee) {
        return form(assignee, "new reason", true, false);
    }

    private record Response(int status, String content) {
    }

    private Response post(String userId, String path, JSONObject json) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.setThrowExceptionOnFailingStatusCode(false);
            wc.getOptions().setRedirectEnabled(false);
            wc.login(userId);
            WebRequest request = new WebRequest(new URL(j.getURL(), path), HttpMethod.POST);
            List<NameValuePair> params = new ArrayList<>();
            if (json != null) {
                params.add(new NameValuePair("json", json.toString()));
            }
            request.setRequestParameters(params);
            wc.addCrumb(request);
            Page page = wc.getPage(request);
            return new Response(page.getWebResponse().getStatusCode(), page.getWebResponse().getContentAsString());
        }
    }

    private int claimBuild(String userId, JSONObject json) throws Exception {
        return post(userId, buildClaimUrl() + "claim", json).status();
    }

    private int unclaimBuild(String userId) throws Exception {
        return post(userId, buildClaimUrl() + "unclaim", null).status();
    }

    private int claimTest(String userId, JSONObject json) throws Exception {
        return post(userId, testClaimUrl() + "claim", json).status();
    }

    private int unclaimTest(String userId) throws Exception {
        return post(userId, testClaimUrl() + "unclaim", null).status();
    }

    private void assertClaimUnchanged(AbstractClaimBuildAction<?> action) {
        assertTrue(action.isClaimed());
        assertEquals(ASSIGNEE, action.getClaimedBy());
        assertEquals(CLAIMER, action.getAssignedBy());
        assertEquals("reason", action.getReason());
        assertTrue(action.isSticky());
        assertEquals(claimDate, action.getClaimDate());
    }

    private static final String TRIGGER_MESSAGE = "claim trigger evaluated";

    /**
     * Configures a Groovy trigger that sets the system message, to detect whether the trigger is evaluated.
     */
    private void givenGroovyTrigger() throws Exception {
        config().setGroovyTrigger(new SecureGroovyScript(
                "jenkins.model.Jenkins.get().systemMessage = '" + TRIGGER_MESSAGE + "'", false, null));
        ScriptApproval approval = ScriptApproval.get();
        for (ScriptApproval.PendingScript pending : new ArrayList<>(approval.getPendingScripts())) {
            approval.approveScript(pending.getHash());
        }
        j.jenkins.setSystemMessage(null);
    }

    private void assertGroovyTriggerNotEvaluated() {
        assertNull(j.jenkins.getSystemMessage());
    }

    private void assertGroovyTriggerEvaluated() {
        assertEquals(TRIGGER_MESSAGE, j.jenkins.getSystemMessage());
    }

    private ClaimBuildAction givenBuildUnclaimed() {
        ClaimBuildAction action = givenBuildClaimed();
        action.unclaim(false);
        return action;
    }

    private void assertUnclaimedWithPreviousReason(AbstractClaimBuildAction<?> action) {
        assertFalse(action.isClaimed());
        assertNull(action.getClaimedBy());
        assertNull(action.getAssignedBy());
        assertNull(action.getClaimDate());
        assertEquals("reason", action.getReason());
    }

    // ---- dropping an item that is not claimed

    @Test
    void droppingAnUnclaimedBuildDoesNothingWhenClaimsAreProtected() throws Exception {
        config().setProtectExistingClaims(true);
        givenGroovyTrigger();
        ClaimBuildAction action = givenBuildUnclaimed();

        assertEquals(REDIRECT, unclaimBuild(READER));
        assertUnclaimedWithPreviousReason(action);
        assertEquals(REDIRECT, unclaimBuild(OWNER));
        assertUnclaimedWithPreviousReason(action);
        assertGroovyTriggerNotEvaluated();
    }

    @Test
    void droppingAnUnclaimedTestDoesNothing() throws Exception {
        config().setProtectExistingClaims(true);
        givenGroovyTrigger();
        assertEquals(REDIRECT, unclaimTest(READER));
        assertFalse(testAction().isClaimed());
        assertGroovyTriggerNotEvaluated();
    }

    // ---- submitting the claim form again without modification

    private static JSONObject unchangedForm() {
        return form(ASSIGNEE, "reason", true, false);
    }

    @Test
    void unchangedFormOnProtectedBuildClaimIsIgnored() throws Exception {
        config().setProtectExistingClaims(true);
        givenGroovyTrigger();
        ClaimBuildAction action = givenBuildClaimed();

        assertEquals(REDIRECT, claimBuild(READER, unchangedForm()));
        assertClaimUnchanged(action);
        assertGroovyTriggerNotEvaluated();

        // an empty reason is the same as no reason
        action.claim(user(ASSIGNEE), null, user(CLAIMER), claimDate, true, false, false);
        assertEquals(REDIRECT, claimBuild(READER, form(ASSIGNEE, "", true, false)));
        assertEquals(ASSIGNEE, action.getClaimedBy());
        assertEquals(CLAIMER, action.getAssignedBy());
        assertEquals(claimDate, action.getClaimDate());
        assertNull(action.getReason());
        assertGroovyTriggerNotEvaluated();
    }

    @Test
    void unchangedFormOnProtectedTestClaimIsIgnored() throws Exception {
        config().setProtectExistingClaims(true);
        config().setProtectedClaimsReasonEditable(true);
        givenTestClaimed();
        assertEquals(REDIRECT, claimTest(READER, unchangedForm()));
        assertClaimUnchanged(testAction());
    }

    @Test
    void protectedBuildClaimFormChangingAnythingIsStillRefused() throws Exception {
        config().setProtectExistingClaims(true);
        ClaimBuildAction action = givenBuildClaimed();
        assertEquals(FORBIDDEN, claimBuild(READER, form(ASSIGNEE, "reason", false, false)));
        assertClaimUnchanged(action);
        assertEquals(FORBIDDEN, claimBuild(READER, form(ASSIGNEE, "reason", true, true)));
        assertClaimUnchanged(action);
        assertEquals(FORBIDDEN, claimBuild(READER, form(CLAIMER, "reason", true, false)));
        assertClaimUnchanged(action);
    }

    @Test
    void unchangedFormFollowsTheUsualPathByDefault() throws Exception {
        givenGroovyTrigger();
        ClaimBuildAction action = givenBuildClaimed();
        assertEquals(REDIRECT, claimBuild(READER, unchangedForm()));
        assertEquals(ASSIGNEE, action.getClaimedBy());
        // as before, the claim is made again in the name of the current user
        assertEquals(READER, action.getAssignedBy());
        assertNotNull(action.getClaimDate());
        assertFalse(claimDate.equals(action.getClaimDate()));
        assertGroovyTriggerEvaluated();
    }

    // ---- forms without failure cause

    @Test
    void reasonFormSubmittedByInvolvedUserIsAccepted() throws Exception {
        assertTrue(ClaimBuildFailureAnalyzer.isBFAEnabled());
        config().setProtectExistingClaims(true);
        config().setProtectedClaimsReasonEditable(true);
        ClaimBuildAction action = givenBuildClaimed();
        // fields of the reason form, e.g. displayed before the user became involved
        JSONObject reasonForm = form(ASSIGNEE, "updated reason", true, false);
        reasonForm.remove("errors");
        assertEquals(REDIRECT, claimBuild(CLAIMER, reasonForm));
        assertEquals("updated reason", action.getReason());
        assertEquals(ASSIGNEE, action.getClaimedBy());
    }

    // ---- everything off

    @Test
    void anyReaderCanChangeClaimsByDefault() throws Exception {
        givenBuildClaimed();
        assertEquals(REDIRECT, claimBuild(READER, form(CLAIMER)));
        assertEquals(CLAIMER, buildAction().getClaimedBy());
        assertEquals(READER, buildAction().getAssignedBy());
        assertEquals(REDIRECT, unclaimBuild(READER));
        assertFalse(buildAction().isClaimed());
    }

    // ---- protect existing claims

    @Test
    void unrelatedReaderCannotTakeOverReassignOrDropProtectedBuildClaim() throws Exception {
        config().setProtectExistingClaims(true);
        ClaimBuildAction action = givenBuildClaimed();

        Response takeOver = post(READER, buildClaimUrl() + "claim", form(READER));
        assertEquals(FORBIDDEN, takeOver.status());
        assertThat(takeOver.content(), containsString("job owners can change this claim"));
        assertClaimUnchanged(action);

        assertEquals(FORBIDDEN, claimBuild(READER, form(OWNER)));
        assertClaimUnchanged(action);

        assertEquals(FORBIDDEN, unclaimBuild(READER));
        assertClaimUnchanged(action);

        // reason edit without the sub-option
        assertEquals(FORBIDDEN, claimBuild(READER, form(ASSIGNEE)));
        assertClaimUnchanged(action);
    }

    @Test
    void claimerCanReassignProtectedBuildClaim() throws Exception {
        config().setProtectExistingClaims(true);
        givenBuildClaimed();
        assertEquals(REDIRECT, claimBuild(CLAIMER, form(READER)));
        assertEquals(READER, buildAction().getClaimedBy());
        assertEquals(CLAIMER, buildAction().getAssignedBy());
    }

    @Test
    void assigneeCanDropProtectedBuildClaim() throws Exception {
        config().setProtectExistingClaims(true);
        givenBuildClaimed();
        assertEquals(REDIRECT, unclaimBuild(ASSIGNEE));
        assertFalse(buildAction().isClaimed());
    }

    @Test
    void claimerCanDropProtectedBuildClaim() throws Exception {
        config().setProtectExistingClaims(true);
        givenBuildClaimed();
        assertEquals(REDIRECT, unclaimBuild(CLAIMER));
        assertFalse(buildAction().isClaimed());
    }

    @Test
    void jobOwnerCanTakeOverProtectedBuildClaim() throws Exception {
        config().setProtectExistingClaims(true);
        givenBuildClaimed();
        assertEquals(REDIRECT, claimBuild(OWNER, form(OWNER)));
        assertEquals(OWNER, buildAction().getClaimedBy());
    }

    @Test
    void adminCanDropProtectedBuildClaim() throws Exception {
        config().setProtectExistingClaims(true);
        givenBuildClaimed();
        assertEquals(REDIRECT, unclaimBuild(ADMIN));
        assertFalse(buildAction().isClaimed());
    }

    @Test
    void protectionDoesNotAffectNewClaims() throws Exception {
        config().setProtectExistingClaims(true);
        assertEquals(REDIRECT, claimBuild(READER, form(READER)));
        assertEquals(READER, buildAction().getClaimedBy());
    }

    @Test
    void anyoneCanEditOnlyTheReasonWhenAllowed() throws Exception {
        config().setProtectExistingClaims(true);
        config().setProtectedClaimsReasonEditable(true);
        ClaimBuildAction action = givenBuildClaimed();

        assertEquals(REDIRECT, claimBuild(READER, form(ASSIGNEE, "updated reason", true, false)));
        assertTrue(action.isClaimed());
        assertEquals("updated reason", action.getReason());
        assertEquals(ASSIGNEE, action.getClaimedBy());
        assertEquals(CLAIMER, action.getAssignedBy());
        assertEquals(claimDate, action.getClaimDate());
        assertTrue(action.isSticky());
    }

    @Test
    void reasonEditChangingAnythingElseIsRefused() throws Exception {
        config().setProtectExistingClaims(true);
        config().setProtectedClaimsReasonEditable(true);
        ClaimBuildAction action = givenBuildClaimed();

        assertEquals(FORBIDDEN, claimBuild(READER, form(ASSIGNEE, "updated reason", false, false)));
        assertClaimUnchanged(action);
        assertEquals(FORBIDDEN, claimBuild(READER, form(ASSIGNEE, "updated reason", true, true)));
        assertClaimUnchanged(action);
        assertEquals(FORBIDDEN, claimBuild(READER, form(OWNER, "updated reason", true, false)));
        assertClaimUnchanged(action);
        assertEquals(FORBIDDEN, unclaimBuild(READER));
        assertClaimUnchanged(action);
    }

    @Test
    void protectedTestClaim() throws Exception {
        config().setProtectExistingClaims(true);
        givenTestClaimed();

        assertEquals(FORBIDDEN, claimTest(READER, form(READER)));
        assertClaimUnchanged(testAction());
        assertEquals(FORBIDDEN, unclaimTest(READER));
        assertClaimUnchanged(testAction());

        assertEquals(REDIRECT, unclaimTest(CLAIMER));
        assertFalse(testAction().isClaimed());
    }

    // ---- system changes stay unrestricted

    @Test
    void stickyClaimIsCopiedToNextBuildWithAllRestrictions() throws Exception {
        config().setProtectExistingClaims(true);
        givenBuildClaimed();
        FreeStyleBuild next = j.buildAndAssertStatus(hudson.model.Result.FAILURE, project);
        ClaimBuildAction nextAction = next.getAction(ClaimBuildAction.class);
        assertTrue(nextAction.isClaimed());
        assertEquals(ASSIGNEE, nextAction.getClaimedBy());
        assertEquals(CLAIMER, nextAction.getAssignedBy());
    }

    // ---- permission resolution

    @Test
    void jobOwnersAreResolvedFromJobPermissions() {
        assertJobOwner(OWNER, true);
        assertJobOwner(ADMIN, true);
        assertJobOwner(READER, false);
        assertJobOwner(ASSIGNEE, false);
    }

    private void assertJobOwner(String userId, boolean expected) {
        try (ACLContext ignored = ACL.as2(user(userId).impersonate2())) {
            assertEquals(expected, ClaimPolicy.currentAccess(project).isJobOwner(), userId);
        }
    }

    // ---- UI helpers

    private <T> T as(String userId, java.util.function.Supplier<T> supplier) {
        try (ACLContext ignored = ACL.as2(user(userId).impersonate2())) {
            return supplier.get();
        }
    }

    @Test
    void uiHelpersAreUnchangedByDefault() {
        ClaimBuildAction action = givenBuildClaimed();
        assertTrue(as(READER, action::canClaim));
        assertTrue(as(READER, action::canReassign));
        assertFalse(as(READER, action::canRelease));
        assertFalse(as(READER, action::canEditReason));
        assertFalse(as(READER, action::isRestrictionNoticeDisplayed));
        assertFalse(as(ASSIGNEE, action::canClaim));
        assertTrue(as(ASSIGNEE, action::canRelease));
        assertTrue(as(ASSIGNEE, action::canReassign));
        // the claimer does not see the drop link, as before
        assertFalse(as(CLAIMER, action::canRelease));
    }

    @Test
    void uiHelpersFollowProtection() {
        config().setProtectExistingClaims(true);
        ClaimBuildAction action = givenBuildClaimed();

        assertFalse(as(READER, action::canClaim));
        assertFalse(as(READER, action::canReassign));
        assertFalse(as(READER, action::canRelease));
        assertFalse(as(READER, action::canEditReason));
        assertTrue(as(READER, action::isRestrictionNoticeDisplayed));
        assertEquals("Only alice, bob or job owners can change this claim.", action.getRestrictionNotice());

        assertTrue(as(CLAIMER, action::canClaim));
        assertTrue(as(CLAIMER, action::canReassign));
        assertTrue(as(CLAIMER, action::canRelease));
        assertFalse(as(CLAIMER, action::isRestrictionNoticeDisplayed));

        assertTrue(as(OWNER, action::canRelease));
        assertFalse(as(OWNER, action::isRestrictionNoticeDisplayed));

        config().setProtectedClaimsReasonEditable(true);
        assertTrue(as(READER, action::canEditReason));
        assertFalse(as(CLAIMER, action::canEditReason));
    }

    @Test
    void restrictionNoticeForSelfClaim() {
        ClaimBuildAction action = buildAction();
        action.claim(user(ASSIGNEE), null, user(ASSIGNEE), claimDate, true, false, false);
        assertEquals("Only alice or job owners can change this claim.", action.getRestrictionNotice());
    }

    @Test
    void buildPageShowsNoticeAndEditsTheReason() throws Exception {
        config().setProtectExistingClaims(true);
        config().setProtectedClaimsReasonEditable(true);
        ClaimBuildAction action = givenBuildClaimed();
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.login(READER);
            HtmlPage page = wc.goTo(build.getUrl());
            assertThat(page.asNormalizedText(), containsString("Only alice, bob or job owners can change this claim."));
            assertNull(page.getElementById("claim"));
            assertNull(page.getElementById("reassign"));

            page.getElementById("editReason").click();
            HtmlForm form = page.getFormByName("claimReason");
            form.getTextAreaByName("reason").setText("edited from the page");
            HtmlFormUtil.submit(form, j.last(form.getElementsByTagName("button")));
        }
        assertEquals("edited from the page", action.getReason());
        assertEquals(ASSIGNEE, action.getClaimedBy());
        assertEquals(CLAIMER, action.getAssignedBy());
        assertEquals(claimDate, action.getClaimDate());
    }

    /**
     * Writes a JUnit report with a single failed test.
     */
    private static final class FailingTestReportBuilder extends org.jvnet.hudson.test.TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> b, Launcher launcher, BuildListener listener)
                throws java.io.IOException, InterruptedException {
            b.getWorkspace().child("report.xml").write(
                    "<testsuite name='pkg.SampleTest' tests='1' failures='1'>"
                            + "<testcase classname='pkg.SampleTest' name='failing' time='0.1'>"
                            + "<failure message='synthetic failure'>synthetic failure</failure>"
                            + "</testcase></testsuite>", "UTF-8");
            return true;
        }
    }
}
