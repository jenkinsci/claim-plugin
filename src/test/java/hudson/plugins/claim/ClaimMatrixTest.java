package hudson.plugins.claim;

import hudson.Launcher;
import hudson.matrix.AxisList;
import hudson.matrix.MatrixBuild;
import hudson.matrix.MatrixProject;
import hudson.matrix.MatrixRun;
import hudson.matrix.TextAxis;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.Result;
import hudson.model.User;
import hudson.plugins.claim.utils.ClaimDialog;
import hudson.security.FullControlOnceLoggedInAuthorizationStrategy;
import org.htmlunit.html.HtmlForm;
import org.htmlunit.html.HtmlFormUtil;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Claims on multi-configuration (matrix) projects: the parent build has its own claim, independent of the claims of
 * its configurations (JENKINS-3675).
 */
@WithJenkins
class ClaimMatrixTest {

    private static final String JOB_NAME = "matrix";

    private JenkinsRule j;
    private MatrixProject project;

    @BeforeEach
    void setUp(JenkinsRule j) throws Exception {
        this.j = j;
        java.util.logging.Logger.getLogger("org.htmlunit").setLevel(java.util.logging.Level.SEVERE);

        j.jenkins.setAuthorizationStrategy(new FullControlOnceLoggedInAuthorizationStrategy());
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());

        project = j.createProject(MatrixProject.class, JOB_NAME);
        project.setAxes(new AxisList(new TextAxis("axis", "good", "bad")));
        project.getBuildersList().add(new FailIfAxisIs("bad"));
        project.getPublishersList().add(new ClaimPublisher());
    }

    @Test
    void failingMatrixBuildParentHasClaimAction() throws Exception {
        MatrixBuild build = j.assertBuildStatus(Result.FAILURE, project.scheduleBuild2(0));

        assertNotNull(build.getAction(ClaimBuildAction.class));
        assertNotNull(run(build, "bad").getAction(ClaimBuildAction.class));
        assertNull(run(build, "good").getAction(ClaimBuildAction.class));
    }

    @Test
    void successfulMatrixBuildParentHasNoClaimAction() throws Exception {
        project.getBuildersList().clear();
        MatrixBuild build = j.buildAndAssertSuccess(project);

        assertNull(build.getAction(ClaimBuildAction.class));
    }

    @Test
    void failingMatrixBuildParentCanBeClaimedWithItsClaimButton() throws Exception {
        MatrixBuild build = j.assertBuildStatus(Result.FAILURE, project.scheduleBuild2(0));

        try (JenkinsRule.WebClient webClient = j.createWebClient()) {
            webClient.login("user1", "user1");
            HtmlPage page = webClient.goTo("job/" + JOB_NAME + "/" + build.getNumber());
            ClaimDialog.click(webClient, page.getHtmlElementById("claim"));
            HtmlForm form = ClaimDialog.form(page, "claim");
            form.getTextAreaByName("reason").setText("parent reason");
            HtmlFormUtil.submit(form, j.last(form.getElementsByTagName("button")));
        }

        ClaimBuildAction parentAction = build.getAction(ClaimBuildAction.class);
        assertTrue(parentAction.isClaimed());
        assertEquals("user1", parentAction.getClaimedBy());
        assertEquals("parent reason", parentAction.getReason());
        // claiming the parent does not claim its configurations
        assertFalse(run(build, "bad").getAction(ClaimBuildAction.class).isClaimed());
    }

    @Test
    void claimingAConfigurationDoesNotClaimTheParent() throws Exception {
        MatrixBuild build = j.assertBuildStatus(Result.FAILURE, project.scheduleBuild2(0));

        claim(run(build, "bad").getAction(ClaimBuildAction.class), false);

        assertTrue(run(build, "bad").getAction(ClaimBuildAction.class).isClaimed());
        assertFalse(build.getAction(ClaimBuildAction.class).isClaimed());
    }

    @Test
    void claimedParentAndConfigurationAreBothOnClaimsReport() throws Exception {
        MatrixBuild build = j.assertBuildStatus(Result.FAILURE, project.scheduleBuild2(0));
        String configurationName = run(build, "bad").getParent().getName();

        claim(build.getAction(ClaimBuildAction.class), false);
        try (JenkinsRule.WebClient webClient = j.createWebClient()) {
            webClient.login("user1", "user1");
            HtmlPage page = webClient.goTo("claims/");
            assertNotNull(page.getElementById("claim.build." + JOB_NAME));
            assertNull(page.getElementById("claim.build." + configurationName));
        }

        claim(run(build, "bad").getAction(ClaimBuildAction.class), false);
        try (JenkinsRule.WebClient webClient = j.createWebClient()) {
            webClient.login("user1", "user1");
            HtmlPage page = webClient.goTo("claims/");
            assertNotNull(page.getElementById("claim.build." + JOB_NAME));
            assertNotNull(page.getElementById("claim.build." + configurationName));
        }
    }

    @Test
    void claimColumnShowsParentClaimBeforeConfigurationClaims() throws Exception {
        MatrixBuild build = j.assertBuildStatus(Result.FAILURE, project.scheduleBuild2(0));
        ClaimColumn column = new ClaimColumn();

        claim(run(build, "bad").getAction(ClaimBuildAction.class), false);
        List<ClaimColumnInformation> configurationOnly = column.getAction(project);
        assertEquals(1, configurationOnly.size());
        assertTrue(configurationOnly.get(0).isMatrix());

        claim(build.getAction(ClaimBuildAction.class), false);
        List<ClaimColumnInformation> parentAndConfiguration = column.getAction(project);
        assertEquals(2, parentAndConfiguration.size());
        assertSame(build.getAction(ClaimBuildAction.class), parentAndConfiguration.get(0).getClaim());
        assertFalse(parentAndConfiguration.get(0).isMatrix());
        assertTrue(parentAndConfiguration.get(1).isMatrix());
    }

    @Test
    void stickyParentClaimIsCopiedToNextFailingParentBuild() throws Exception {
        MatrixBuild first = j.assertBuildStatus(Result.FAILURE, project.scheduleBuild2(0));
        claim(first.getAction(ClaimBuildAction.class), true);

        MatrixBuild second = j.assertBuildStatus(Result.FAILURE, project.scheduleBuild2(0));

        ClaimBuildAction secondAction = second.getAction(ClaimBuildAction.class);
        assertTrue(secondAction.isClaimed());
        assertEquals("user1", secondAction.getClaimedBy());
    }

    private static MatrixRun run(MatrixBuild build, String axisValue) {
        return build.getExactRuns().stream()
                .filter(r -> axisValue.equals(r.getParent().getCombination().get("axis")))
                .findFirst()
                .orElseThrow();
    }

    private static void claim(ClaimBuildAction action, boolean sticky) {
        User user1 = User.getById("user1", true);
        action.claim(user1, "reason", user1, new Date(), sticky, false, false);
    }

    /**
     * Fails the configuration build whose axis has the given value.
     */
    private static final class FailIfAxisIs extends TestBuilder {
        private final String failingValue;

        FailIfAxisIs(String failingValue) {
            this.failingValue = failingValue;
        }

        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
            return !failingValue.equals(build.getBuildVariables().get("axis"));
        }
    }
}
