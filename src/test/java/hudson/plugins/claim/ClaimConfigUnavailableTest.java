package hudson.plugins.claim;

import hudson.ExtensionList;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.User;
import hudson.util.ListBoxModel;
import jenkins.model.GlobalConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.Issue;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.util.Collections;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Claim actions and notifications must keep working when the global {@link ClaimConfig} cannot be looked up,
 * for instance while Jenkins is starting or reloading its extensions.
 */
@Issue({"JENKINS-69664", "517"})
@WithJenkins
class ClaimConfigUnavailableTest {

    private JenkinsRule j;
    private ExtensionList<GlobalConfiguration> configurations;
    private ClaimConfig removedConfig;

    @BeforeEach
    void setUp(JenkinsRule j) {
        this.j = j;
        configurations = GlobalConfiguration.all();
    }

    @AfterEach
    void restoreConfig() {
        if (removedConfig != null) {
            configurations.add(removedConfig);
        }
    }

    private void removeClaimConfig() {
        removedConfig = ClaimConfig.get();
        assertNotNull(removedConfig);
        assertTrue(configurations.remove(removedConfig));
        assertNull(ClaimConfig.get());
    }

    @Test
    void buildActionCanBeCreatedAndUsesDefaults() {
        removeClaimConfig();

        ClaimBuildAction action = assertDoesNotThrow(() -> new ClaimBuildAction());

        assertFalse(action.isTransientClaim(), "claims are sticky by default");
        assertTrue(action.isSticky());
        assertFalse(action.isPropagateToFollowingBuildsByDefault());
    }

    @Test
    void testActionCanBeCreated() {
        removeClaimConfig();

        ClaimTestAction action = assertDoesNotThrow(
                () -> new ClaimTestAction(new ClaimTestDataPublisher.Data(null, false), "junit/pkg/Suite/testCase"));

        assertFalse(action.isTransientClaim());
    }

    @Test
    void buildCanBeClaimedAndUnclaimed() throws Exception {
        FreeStyleProject project = j.createFreeStyleProject("failing");
        project.getBuildersList().add(new FailureBuilder());
        project.getPublishersList().add(new ClaimPublisher());
        FreeStyleBuild build = j.buildAndAssertStatus(hudson.model.Result.FAILURE, project);
        ClaimBuildAction action = build.getAction(ClaimBuildAction.class);
        assertNotNull(action);
        User claimer = User.get("claimer", true, Collections.emptyMap());

        removeClaimConfig();

        assertDoesNotThrow(() -> action.claim(claimer, "synthetic reason", claimer, new Date(), true, false, true));
        assertTrue(action.isClaimed());
        assertDoesNotThrow(() -> action.unclaim(true));
        assertFalse(action.isClaimed());
    }

    @Test
    void emailsAreSkipped() {
        User assignee = User.get("assignee", true, Collections.emptyMap());
        User assigner = User.get("assigner", true, Collections.emptyMap());
        removeClaimConfig();

        assertDoesNotThrow(() -> ClaimEmailer.sendInitialBuildClaimEmailIfConfigured(
                assignee, assigner, "build", "reason", "job/x/1/"));
        assertDoesNotThrow(() -> ClaimEmailer.sendInitialTestClaimEmailIfConfigured(
                assignee, assigner, "test", "reason", "job/x/1/"));
        assertDoesNotThrow(() -> ClaimEmailer.sendRepeatedBuildClaimEmailIfConfigured(
                assignee, "build", "job/x/1/"));
        assertDoesNotThrow(() -> ClaimEmailer.sendRepeatedTestClaimEmailIfConfigured(
                assignee, "test", "job/x/1/", Collections.emptyList()));
    }

    @Test
    void assigneeListCanBeFilled() {
        User.get("someone", true, Collections.emptyMap());
        removeClaimConfig();

        ListBoxModel items = assertDoesNotThrow(
                () -> DescribableTestAction.DESCRIPTOR.fillAssigneeItems(null));

        assertEquals(1, items.stream().filter(o -> o.value.equals("someone")).count());
    }
}
