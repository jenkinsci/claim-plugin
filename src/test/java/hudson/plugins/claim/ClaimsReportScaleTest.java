package hudson.plugins.claim;

import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.model.RootAction;
import hudson.model.User;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.junit.JUnitResultArchiver;
import hudson.tasks.junit.TestResultAction;
import hudson.tasks.test.AbstractTestResultAction;
import hudson.util.RunList;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.io.IOException;
import java.lang.ref.Reference;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The claims report lists every claim (#454) and does not read the test results of builds without claimed tests
 * (#514).
 */
@WithJenkins
class ClaimsReportScaleTest {

    private static final String FAILING_TESTS_XML = "<testsuite name='pkg.S' tests='3' failures='2'>"
            + "<testcase classname='pkg.S' name='tA'><failure message='boom'>boom</failure></testcase>"
            + "<testcase classname='pkg.S' name='tB'><failure message='boom'>boom</failure></testcase>"
            + "<testcase classname='pkg.S' name='tC'/>"
            + "</testsuite>";

    private JenkinsRule j;
    private User alice;

    @BeforeEach
    void setUp(JenkinsRule j) {
        this.j = j;
        java.util.logging.Logger.getLogger("org.htmlunit").setLevel(java.util.logging.Level.SEVERE);
        alice = User.getById("alice", true);
    }

    private static final class ReportBuilder extends org.jvnet.hudson.test.TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> b, Launcher launcher, BuildListener listener)
                throws IOException, InterruptedException {
            b.getWorkspace().child("report.xml").write(FAILING_TESTS_XML, "UTF-8");
            return true;
        }
    }

    private FreeStyleProject failingJobWithTests(String name, boolean claimTestData) throws Exception {
        FreeStyleProject p = j.createFreeStyleProject(name);
        p.getBuildersList().add(new ReportBuilder());
        p.getBuildersList().add(new hudson.plugins.claim.utils.TestBuilder());
        p.getPublishersList().add(new ClaimPublisher());
        JUnitResultArchiver archiver = new JUnitResultArchiver("report.xml");
        if (claimTestData) {
            archiver.setTestDataPublishers(List.of(new ClaimTestDataPublisher(false)));
        }
        p.getPublishersList().add(archiver);
        return p;
    }

    private static ClaimTestAction testClaim(FreeStyleBuild b, String testName) {
        for (CaseResult cr : b.getAction(TestResultAction.class).getFailedTests()) {
            if (cr.getName().equals(testName)) {
                return cr.getTestAction(ClaimTestAction.class);
            }
        }
        throw new AssertionError("no failed test " + testName);
    }

    private void claim(AbstractClaimBuildAction<?> action) {
        action.claim(alice, "synthetic reason", alice, new Date(), true, false, false);
    }

    @Test
    void reportListsMoreThanFiftyClaims() throws Exception {
        final int total = 55;
        for (int i = 0; i < total; i++) {
            FreeStyleProject p = failingJobWithTests(String.format("job-%02d", i), true);
            FreeStyleBuild b = j.assertBuildStatus(Result.FAILURE, p.scheduleBuild2(0));
            claim(b.getAction(ClaimBuildAction.class));
            claim(testClaim(b, "tA"));
            b.save();
        }

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("claims/");
            assertEquals(String.valueOf(total), page.getElementById("claim-nb-project-claims").getTextContent());
            assertEquals(String.valueOf(total), page.getElementById("claim-nb-testfailure-claims").getTextContent());
            for (int i = 0; i < total; i++) {
                String job = String.format("job-%02d", i);
                assertTrue(page.getElementById("claim.build." + job) != null, "claimed build of " + job + " listed");
            }
            List<DomElement> tables = page.getByXPath("//table[contains(@class,'jenkins-table')]");
            assertEquals(2, tables.size());
            assertEquals(total, tables.get(0).getByXPath("./tbody/tr").size(), "one row per claimed build");
            assertEquals(total, tables.get(1).getByXPath("./tbody/tr").size(), "one row per claimed test");
        }
    }

    @Test
    void reportComputesBuildsOnce() throws Exception {
        FreeStyleProject p = failingJobWithTests("job", false);
        FreeStyleBuild b = j.assertBuildStatus(Result.FAILURE, p.scheduleBuild2(0));
        claim(b.getAction(ClaimBuildAction.class));

        CountingReport report = j.jenkins.getExtensionList(RootAction.class).get(CountingReport.class);
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo(report.getUrlName() + "/");
            assertEquals("1", page.getElementById("claim-nb-project-claims").getTextContent());
        }
        assertEquals(1, report.getBuildsCalls.get());
    }

    @TestExtension("reportComputesBuildsOnce")
    public static class CountingReport extends AbstractAssignedClaimsReport implements RootAction {
        final AtomicInteger getBuildsCalls = new AtomicInteger();

        @Override
        public RunList getBuilds() {
            getBuildsCalls.incrementAndGet();
            return super.getBuilds();
        }

        @Override
        public String getUrlName() {
            return "counting-claims";
        }
    }

    @Test
    void claimDataTellsWhetherTestsAreClaimedWithoutLoadingResults() throws Exception {
        FreeStyleProject p = failingJobWithTests("job", true);
        FreeStyleBuild b = j.assertBuildStatus(Result.FAILURE, p.scheduleBuild2(0));
        assertFalse(ClaimTestDataPublisher.Data.mayHaveClaimedTests(b), "no claim yet");

        ClaimTestAction claimA = testClaim(b, "tA");
        claim(claimA);
        b.save();
        assertTrue(ClaimTestDataPublisher.Data.mayHaveClaimedTests(b), "tA claimed");

        // read again from disk, as after a restart: the claim data comes from build.xml
        p.getLazyBuildMixIn()._getRuns().purgeCache();
        FreeStyleBuild reloaded = p.getBuildByNumber(1);
        assertNotSame(b, reloaded);
        assertTrue(ClaimTestDataPublisher.Data.mayHaveClaimedTests(reloaded), "tA claim read from build.xml");

        testClaim(reloaded, "tA").unclaim(false);
        reloaded.save();
        assertFalse(ClaimTestDataPublisher.Data.mayHaveClaimedTests(reloaded), "tA unclaimed");

        p.getLazyBuildMixIn()._getRuns().purgeCache();
        assertFalse(ClaimTestDataPublisher.Data.mayHaveClaimedTests(p.getBuildByNumber(1)),
                "unclaimed state read from build.xml");
    }

    @Test
    void buildsWithoutClaimDataAreStillScanned() throws Exception {
        FreeStyleProject p = failingJobWithTests("job", false);
        FreeStyleBuild b = j.assertBuildStatus(Result.FAILURE, p.scheduleBuild2(0));
        assertTrue(ClaimTestDataPublisher.Data.mayHaveClaimedTests(b), "unknown claim data: results must be read");
    }

    @Test
    void reportDoesNotReadTestResultsOfBuildsWithoutClaimedTests() throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("job");
        p.getBuildersList().add(new hudson.plugins.claim.utils.TestBuilder());
        FreeStyleBuild b = j.assertBuildStatus(Result.FAILURE, p.scheduleBuild2(0));
        CountingTestResultAction results = new CountingTestResultAction();
        b.addAction(results);
        ClaimTestDataPublisher.Data data = new ClaimTestDataPublisher.Data(b, false);

        new ClaimedBuildsReport().getTestFailuresWithClaim();
        assertEquals(0, results.failedTestsCalls.get(), "no claimed test: results not read");

        claim(new ClaimTestAction(data, "junit/pkg/S/tA"));
        new ClaimedBuildsReport().getTestFailuresWithClaim();
        assertEquals(1, results.failedTestsCalls.get(), "claimed test: results read");
        Reference.reachabilityFence(data);
    }

    private static final class CountingTestResultAction extends AbstractTestResultAction<CountingTestResultAction> {
        final AtomicInteger failedTestsCalls = new AtomicInteger();

        @Override
        public int getFailCount() {
            return 1;
        }

        @Override
        public int getTotalCount() {
            return 1;
        }

        @Override
        public Object getResult() {
            return null;
        }

        @Override
        public List<CaseResult> getFailedTests() {
            failedTestsCalls.incrementAndGet();
            return List.of();
        }
    }
}
