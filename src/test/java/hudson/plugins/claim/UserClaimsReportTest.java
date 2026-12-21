package hudson.plugins.claim;

import org.htmlunit.html.HtmlPage;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.model.User;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.junit.JUnitResultArchiver;
import hudson.tasks.junit.TestResultAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.io.IOException;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@WithJenkins
class UserClaimsReportTest {

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule j) {
        this.j = j;
        java.util.logging.Logger.getLogger("org.htmlunit").setLevel(java.util.logging.Level.SEVERE);
    }

    private FreeStyleProject createFailingJobWithName(String jobName) throws IOException,
            InterruptedException, ExecutionException {
        FreeStyleProject project = j.createFreeStyleProject(jobName);
        project.getBuildersList().add(new FailureBuilder());
        project.getPublishersList().add(new ClaimPublisher());
        project.scheduleBuild2(0).get();
        return project;
    }

    @Test
    void userAssignedFailedJobsShouldBeVisibleInUserClaimReport() throws Exception {
        long timestamp = System.currentTimeMillis();

        FreeStyleProject job1 = createFailingJobWithName("job1-" + timestamp);
        FreeStyleProject job2 = createFailingJobWithName("job2-" + timestamp);
        FreeStyleProject job3 = createFailingJobWithName("job3-" + timestamp);

        User userA = User.get("userA-" + timestamp, true, Collections.emptyMap());
        User userB = User.get("userB-" + timestamp, true, Collections.emptyMap());
        User userC = User.get("userC-" + timestamp, true, Collections.emptyMap());

        // none claimed
        verifyUserClaims(userA, 0, 0);
        verifyUserClaims(userB, 0, 0);
        verifyUserClaims(userC, 0, 0);

        // job1 claimed by A
        ClaimBuildAction claimAction1 = job1.getLastBuild().getAction(ClaimBuildAction.class);
        claimAction1.applyClaim(userA, "test reason", userB, new Date(), true, true);
        verifyUserClaims(userA, 1, 0);
        verifyUserClaims(userB, 0, 0);
        verifyUserClaims(userC, 0, 0);

        // job2 claimed by C
        ClaimBuildAction claimAction2 = job2.getLastBuild().getAction(ClaimBuildAction.class);
        claimAction2.applyClaim(userC, "test reason", userB, new Date(), true, true);
        verifyUserClaims(userA, 1, 0);
        verifyUserClaims(userB, 0, 0);
        verifyUserClaims(userC, 1, 0);

        // job3 claimed by C
        ClaimBuildAction claimAction3 = job3.getLastBuild().getAction(ClaimBuildAction.class);
        claimAction3.applyClaim(userC, "test reason", userA, new Date(), true, true);
        verifyUserClaims(userA, 1, 0);
        verifyUserClaims(userB, 0, 0);
        verifyUserClaims(userC, 2, 0);
    }

    @Test
    void userAssignedFailedJobsUnderADifferentIdForSameUserShouldBeVisibleInUserClaimReport() throws Exception {
        long timestamp = System.currentTimeMillis();

        FreeStyleProject job1 = createFailingJobWithName("job1-" + timestamp);

        User userA = User.get("userA-" + timestamp, true, Collections.emptyMap());
        assertNotEquals("Fix the test setup to ensure this condition", userA.getId().toLowerCase(), userA.getId());
        User userALowerCasedId = User.get(userA.getId().toLowerCase(), true, Collections.emptyMap());

        // none claimed
        verifyUserClaims(userA, 0, 0);

        // job1 claimed by A
        ClaimBuildAction claimAction1 = job1.getLastBuild().getAction(ClaimBuildAction.class);
        claimAction1.applyClaim(userALowerCasedId, "test reason", userA, new Date(), true, true);

        verifyUserClaims(userA, 1, 0);
    }

    /** A user ID that Jenkins no longer knows, e.g. after a security realm migration. */
    private static final String UNKNOWN_USER_ID = "old-ldap-id";

    @Test
    void buildClaimedByUnknownUserDoesNotHideOtherClaims() throws Exception {
        FreeStyleProject unknownJob = createFailingJobWithName("a-claimed-by-unknown");
        FreeStyleProject aliceJob = createFailingJobWithName("b-claimed-by-alice");
        User alice = User.get("alice", true, Collections.emptyMap());
        User bob = User.get("bob", true, Collections.emptyMap());

        unknownJob.getLastBuild().getAction(ClaimBuildAction.class)
                .applyClaim(bob, "synthetic reason", bob, new Date(), true, false);
        unknownJob.getLastBuild().getAction(ClaimBuildAction.class).setClaimedBy(UNKNOWN_USER_ID);
        aliceJob.getLastBuild().getAction(ClaimBuildAction.class)
                .applyClaim(alice, "synthetic reason", bob, new Date(), true, false);
        assertNull(User.get(UNKNOWN_USER_ID, false, Collections.emptyMap()), "test setup: user must be unknown");

        verifyUserClaims(alice, 1, 0);
        verifyUserClaims(bob, 0, 0);
    }

    @Test
    void testClaimedByUnknownUserDoesNotHideOtherClaims() throws Exception {
        FreeStyleProject project = j.createFreeStyleProject("tests-claimed-by-unknown");
        project.getBuildersList().add(new FailingTestsBuilder());
        JUnitResultArchiver archiver = new JUnitResultArchiver("report.xml");
        archiver.setTestDataPublishers(List.of(new ClaimTestDataPublisher(true)));
        project.getPublishersList().add(archiver);
        FreeStyleBuild build = j.buildAndAssertStatus(Result.UNSTABLE, project);
        User alice = User.get("alice", true, Collections.emptyMap());
        User bob = User.get("bob", true, Collections.emptyMap());

        for (CaseResult result : build.getAction(TestResultAction.class).getResult().getFailedTests()) {
            ClaimTestAction action = result.getTestAction(ClaimTestAction.class);
            if (result.getName().equals("first")) {
                action.claim(bob, "synthetic reason", bob, new Date(), true, false, false);
                action.setClaimedBy(UNKNOWN_USER_ID);
            } else {
                action.claim(alice, "synthetic reason", bob, new Date(), true, false, false);
            }
        }
        assertNull(User.get(UNKNOWN_USER_ID, false, Collections.emptyMap()), "test setup: user must be unknown");

        verifyUserClaims(alice, 0, 1);
        verifyUserClaims(bob, 0, 0);
    }

    private static final class FailingTestsBuilder extends TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> b, Launcher launcher, BuildListener listener)
                throws IOException, InterruptedException {
            b.getWorkspace().child("report.xml").write(
                    "<testsuite name='pkg.SampleTest' tests='2' failures='2'>"
                            + "<testcase classname='pkg.SampleTest' name='first' time='0.1'>"
                            + "<failure message='synthetic failure'>synthetic failure</failure></testcase>"
                            + "<testcase classname='pkg.SampleTest' name='second' time='0.1'>"
                            + "<failure message='synthetic failure'>synthetic failure</failure></testcase>"
                            + "</testsuite>", "UTF-8");
            return true;
        }
    }

    private void verifyUserClaims(User user, int nbProjectClaims, int nbTestFailureClaims) throws Exception {
        try(JenkinsRule.WebClient client = j.createWebClient()) {
            HtmlPage page = client.goTo("user/" + user.getId() + "/claims/");
            j.assertXPathValue(page, "id('claim-nb-project-claims')", String.valueOf(nbProjectClaims));
            j.assertXPathValue(page, "id('claim-nb-testfailure-claims')", String.valueOf(nbTestFailureClaims));
        }
    }
}
