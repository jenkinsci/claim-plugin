package hudson.plugins.claim;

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
import org.htmlunit.html.HtmlPage;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.io.IOException;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Claims of disabled jobs are left out of the claims report (JENKINS-21850, #459).
 */
@WithJenkins
class ClaimReportDisabledJobsTest {

    private JenkinsRule j;
    private User alice;

    @BeforeEach
    void setUp(JenkinsRule j) {
        this.j = j;
        java.util.logging.Logger.getLogger("org.htmlunit").setLevel(java.util.logging.Level.SEVERE);
        alice = User.getById("alice", true);
    }

    private FreeStyleProject createClaimedFailingFreestyleJob(String name) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject(name);
        project.getBuildersList().add(new FailureBuilder());
        project.getPublishersList().add(new ClaimPublisher());
        FreeStyleBuild build = j.buildAndAssertStatus(Result.FAILURE, project);
        build.getAction(ClaimBuildAction.class).claim(alice, "synthetic reason", alice, new Date(), true, false, false);
        return project;
    }

    private HtmlPage claimsReport() throws Exception {
        try (JenkinsRule.WebClient client = j.createWebClient()) {
            return client.goTo("claims/");
        }
    }

    @Test
    void disabledFreestyleJobIsNotListed() throws Exception {
        FreeStyleProject enabled = createClaimedFailingFreestyleJob("enabled-job");
        FreeStyleProject disabled = createClaimedFailingFreestyleJob("disabled-job");
        disabled.disable();

        HtmlPage page = claimsReport();

        assertNotNull(page.getElementById("claim.build." + enabled.getName()));
        assertNull(page.getElementById("claim.build." + disabled.getName()));
        assertEquals("1", page.getElementById("claim-nb-project-claims").getTextContent());
    }

    @Test
    void reEnabledFreestyleJobIsListedAgain() throws Exception {
        FreeStyleProject project = createClaimedFailingFreestyleJob("toggled-job");
        project.disable();
        project.enable();

        assertNotNull(claimsReport().getElementById("claim.build." + project.getName()));
    }

    @Test
    void disabledPipelineJobIsNotListed() throws Exception {
        WorkflowJob job = j.jenkins.createProject(WorkflowJob.class, "disabled-pipeline");
        job.setDefinition(new CpsFlowDefinition("""
                properties([allowBrokenBuildClaiming()])
                error('synthetic failure')""", true));
        WorkflowRun run = j.buildAndAssertStatus(Result.FAILURE, job);
        run.getAction(ClaimBuildAction.class).claim(alice, "synthetic reason", alice, new Date(), true, false, false);
        assertNotNull(claimsReport().getElementById("claim.build." + job.getName()));

        job.setDisabled(true);

        assertNull(claimsReport().getElementById("claim.build." + job.getName()));
    }

    @Test
    void claimedTestOfDisabledJobIsNotListed() throws Exception {
        FreeStyleProject project = j.createFreeStyleProject("disabled-tests-job");
        project.getBuildersList().add(new FailingTestBuilder());
        JUnitResultArchiver archiver = new JUnitResultArchiver("report.xml");
        archiver.setTestDataPublishers(List.of(new ClaimTestDataPublisher(true)));
        project.getPublishersList().add(archiver);
        FreeStyleBuild build = j.buildAndAssertStatus(Result.UNSTABLE, project);
        CaseResult failedTest = build.getAction(TestResultAction.class).getResult().getFailedTests().get(0);
        failedTest.getTestAction(ClaimTestAction.class).claim(alice, "synthetic reason", alice, new Date(), true, false, false);
        assertEquals("1", claimsReport().getElementById("claim-nb-testfailure-claims").getTextContent());

        project.disable();

        assertEquals("0", claimsReport().getElementById("claim-nb-testfailure-claims").getTextContent());
    }

    private static final class FailingTestBuilder extends org.jvnet.hudson.test.TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> b, Launcher launcher, BuildListener listener)
                throws IOException, InterruptedException {
            b.getWorkspace().child("report.xml").write(
                    "<testsuite name='pkg.SampleTest' tests='1' failures='1'>"
                            + "<testcase classname='pkg.SampleTest' name='broken' time='0.1'>"
                            + "<failure message='synthetic failure'>synthetic failure</failure></testcase>"
                            + "</testsuite>", "UTF-8");
            return true;
        }
    }
}
