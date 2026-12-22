package hudson.plugins.claim;

import hudson.PluginManager;
import hudson.PluginWrapper;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.ListView;
import hudson.model.Result;
import hudson.model.User;
import hudson.model.listeners.RunListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.RealJenkinsExtension;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The matrix-project plugin is an optional dependency: claims and the claim column keep working without it.
 * <p>
 * Runs a real Jenkins without matrix-project, which {@code JenkinsRule} cannot do as the plugin is on the test
 * classpath. build-failure-analyzer, an optional dependency of claim, requires matrix-project and is left out too.
 */
class ClaimWithoutMatrixProjectTest {

    @RegisterExtension
    private final RealJenkinsExtension extension = new RealJenkinsExtension()
            .omitPlugins("matrix-project", "build-failure-analyzer");

    @Test
    void claimsWorkWithoutMatrixProject() throws Throwable {
        extension.then((RealJenkinsExtension.Step) ClaimWithoutMatrixProjectTest::claimsWorkWithoutMatrixProject);
    }

    private static void claimsWorkWithoutMatrixProject(JenkinsRule r) throws Throwable {
        PluginManager pluginManager = r.jenkins.getPluginManager();
        assertNull(pluginManager.getPlugin("matrix-project"));
        PluginWrapper claimPlugin = pluginManager.getPlugin("claim");
        assertNotNull(claimPlugin);
        assertTrue(claimPlugin.isActive());
        assertTrue(pluginManager.getFailedPlugins().stream().noneMatch(f -> f.name.equals("claim")));
        // the extension making matrix parent builds claimable is left out
        assertTrue(RunListener.all().stream()
                .noneMatch(l -> l.getClass().getName().equals("hudson.plugins.claim.ClaimMatrixRunListener")));

        FreeStyleProject project = r.createFreeStyleProject("freestyle");
        project.getPublishersList().add(new ClaimPublisher());
        project = r.configRoundtrip(project);
        assertNotNull(project.getPublishersList().get(ClaimPublisher.class));
        assertTrue(project.getConfigFile().asString().contains("<hudson.plugins.claim.ClaimPublisher"));
        // added after the round trip, which drops it as its descriptor is not shown on the configuration page
        project.getBuildersList().add(new FailureBuilder());

        FreeStyleBuild build = r.buildAndAssertStatus(Result.FAILURE, project);
        ClaimBuildAction action = build.getAction(ClaimBuildAction.class);
        assertNotNull(action);
        User user1 = User.getById("user1", true);
        action.claim(user1, "reason", user1, new Date(), false, false, false);
        assertTrue(action.isClaimed());

        List<ClaimColumnInformation> column = new ClaimColumn().getAction(project);
        assertEquals(1, column.size());
        assertSame(action, column.get(0).getClaim());
        assertFalse(column.get(0).isMatrix());

        ListView view = new ListView("claims", r.jenkins);
        view.getColumns().add(new ClaimColumn());
        view.add(project);
        r.jenkins.addView(view);
        try (JenkinsRule.WebClient webClient = r.createWebClient()) {
            webClient.goTo("view/claims/");
            webClient.goTo(build.getUrl());
            webClient.goTo("claims/");
        }
    }
}
