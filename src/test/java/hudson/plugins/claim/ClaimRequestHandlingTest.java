package hudson.plugins.claim;

import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.plugins.claim.utils.TestBuilder;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.junit.JUnitResultArchiver;
import hudson.tasks.junit.TestResultAction;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Handling of claim and unclaim requests that do not match the usual form submission: dropping an item that is not
 * claimed, and claim forms without the failure cause field.
 */
@WithJenkins
class ClaimRequestHandlingTest {

    private static final String ASSIGNEE = "alice";
    private static final String CLAIMER = "bob";
    private static final String READER = "carol";

    private static final int REDIRECT = HttpURLConnection.HTTP_MOVED_TEMP;

    private static final String TRIGGER_MESSAGE = "claim trigger evaluated";

    private JenkinsRule j;
    private FreeStyleBuild build;
    private FreeStyleBuild testBuild;

    @BeforeEach
    void setUp(JenkinsRule j) throws Exception {
        this.j = j;
        java.util.logging.Logger.getLogger("org.htmlunit").setLevel(java.util.logging.Level.SEVERE);
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());

        FreeStyleProject project = j.createFreeStyleProject("x");
        project.getBuildersList().add(new TestBuilder());
        project.getPublishersList().add(new ClaimPublisher());
        build = j.buildAndAssertStatus(hudson.model.Result.FAILURE, project);

        FreeStyleProject testProject = j.createFreeStyleProject("t");
        testProject.getBuildersList().add(new FailingTestReportBuilder());
        JUnitResultArchiver archiver = new JUnitResultArchiver("report.xml");
        archiver.setTestDataPublishers(List.of(new ClaimTestDataPublisher(false)));
        testProject.getPublishersList().add(archiver);
        testBuild = j.buildAndAssertStatus(hudson.model.Result.UNSTABLE, testProject);

        MockAuthorizationStrategy strategy = new MockAuthorizationStrategy();
        strategy.grant(Jenkins.READ).everywhere().toAuthenticated();
        strategy.grant(Item.READ).onItems(project, testProject).to(ASSIGNEE, CLAIMER, READER);
        j.jenkins.setAuthorizationStrategy(strategy);

        for (String id : new String[] {ASSIGNEE, CLAIMER, READER}) {
            User.getById(id, true);
        }
    }

    // ---- helpers

    private static User user(String id) {
        return User.getById(id, false);
    }

    private ClaimBuildAction buildAction() {
        return build.getAction(ClaimBuildAction.class);
    }

    private ClaimBuildAction givenBuildUnclaimed() {
        ClaimBuildAction action = buildAction();
        action.claim(user(ASSIGNEE), "reason", user(CLAIMER), new Date(1_000_000L), true, false, false);
        action.unclaim(false);
        return action;
    }

    private CaseResult failedTest() {
        return testBuild.getAction(TestResultAction.class).getResult().getFailedTests().get(0);
    }

    private ClaimTestAction testAction() {
        return failedTest().getTestAction(ClaimTestAction.class);
    }

    private String buildClaimUrl() {
        return build.getUrl() + "claim/";
    }

    private String testClaimUrl() {
        return testBuild.getUrl() + "testReport/" + failedTest().getId().substring("junit/".length()) + "/claim/";
    }

    private static JSONObject form(String assignee) {
        JSONObject json = new JSONObject();
        json.put("assignee", assignee);
        json.put("reason", "new reason");
        json.put("sticky", true);
        json.put("propagateToFollowingBuilds", false);
        // the Build Failure Analyzer plugin is installed in tests
        json.put("errors", ClaimBuildFailureAnalyzer.DEFAULT_ERROR);
        return json;
    }

    private int post(String userId, String path, JSONObject json) throws Exception {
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
            return page.getWebResponse().getStatusCode();
        }
    }

    private int claimBuild(String userId, JSONObject json) throws Exception {
        return post(userId, buildClaimUrl() + "claim", json);
    }

    private int unclaimBuild(String userId) throws Exception {
        return post(userId, buildClaimUrl() + "unclaim", null);
    }

    private int unclaimTest(String userId) throws Exception {
        return post(userId, testClaimUrl() + "unclaim", null);
    }

    /**
     * Configures a Groovy trigger that sets the system message, to detect whether the trigger is evaluated.
     */
    private void givenGroovyTrigger() throws Exception {
        ClaimConfig.get().setGroovyTrigger(new SecureGroovyScript(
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

    private void assertUnclaimedWithPreviousReason(AbstractClaimBuildAction<?> action) {
        assertFalse(action.isClaimed());
        assertNull(action.getClaimedBy());
        assertNull(action.getAssignedBy());
        assertNull(action.getClaimDate());
        assertEquals("reason", action.getReason());
    }

    // ---- dropping an item that is not claimed

    @Test
    void droppingAnUnclaimedBuildDoesNothing() throws Exception {
        givenGroovyTrigger();
        ClaimBuildAction action = givenBuildUnclaimed();

        assertEquals(REDIRECT, unclaimBuild(READER));
        assertUnclaimedWithPreviousReason(action);
        assertGroovyTriggerNotEvaluated();

        // the trigger is evaluated on actual changes
        assertEquals(REDIRECT, claimBuild(READER, form(READER)));
        assertGroovyTriggerEvaluated();
    }

    @Test
    void droppingAnUnclaimedTestDoesNothing() throws Exception {
        givenGroovyTrigger();
        assertEquals(REDIRECT, unclaimTest(READER));
        assertFalse(testAction().isClaimed());
        assertGroovyTriggerNotEvaluated();
    }

    // ---- forms without failure cause

    @Test
    void formWithoutFailureCauseIsAccepted() throws Exception {
        assertTrue(ClaimBuildFailureAnalyzer.isBFAEnabled());
        JSONObject withoutErrors = form(READER);
        withoutErrors.remove("errors");
        assertEquals(REDIRECT, claimBuild(READER, withoutErrors));
        assertEquals(READER, buildAction().getClaimedBy());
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
