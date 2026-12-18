package hudson.plugins.claim;

import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.security.HudsonPrivateSecurityRealm;
import hudson.util.ListBoxModel;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Users who are known to Jenkins but can no longer be found in the user directory (e.g. removed accounts) are never
 * proposed nor accepted as assignees when assignees must be able to read the job.
 */
@WithJenkins
class ClaimUnknownAssigneeTest {

    private static final String CURRENT = "carol";
    private static final String KNOWN = "alice";
    /** Has a Jenkins user record, but no account in the user directory. */
    private static final String REMOVED = "ghost";

    private FreeStyleProject project;

    @BeforeEach
    void setUp(JenkinsRule j) throws Exception {
        HudsonPrivateSecurityRealm realm = new HudsonPrivateSecurityRealm(false, false, null);
        realm.createAccount(CURRENT, "synthetic-pass-" + CURRENT);
        realm.createAccount(KNOWN, "synthetic-pass-" + KNOWN);
        j.jenkins.setSecurityRealm(realm);
        User.getById(REMOVED, true);

        project = j.createFreeStyleProject("x");
        MockAuthorizationStrategy strategy = new MockAuthorizationStrategy();
        strategy.grant(Jenkins.READ, Item.READ).everywhere().toAuthenticated();
        j.jenkins.setAuthorizationStrategy(strategy);
    }

    private String[] assignees() {
        try (ACLContext ignored = ACL.as2(User.getById(CURRENT, false).impersonate2())) {
            ListBoxModel items = DescribableTestAction.DESCRIPTOR.fillAssigneeItems(project);
            return items.stream().map(o -> o.value).filter(o -> !ACL.SYSTEM_USERNAME.equals(o))
                    .toArray(String[]::new);
        }
    }

    @Test
    void removedUserIsListedByDefault() {
        assertArrayEquals(new String[] {CURRENT, KNOWN, REMOVED}, assignees());
    }

    @Test
    void removedUserIsSkippedWithoutError() {
        ClaimConfig.get().setAssigneesMustReadJob(true);
        assertArrayEquals(new String[] {CURRENT, KNOWN}, assignees());
    }

    @Test
    void removedUserCannotReadTheJob() {
        assertFalse(ClaimPolicy.canUserRead(project, REMOVED));
        assertTrue(ClaimPolicy.canUserRead(project, KNOWN));
        assertFalse(ClaimPolicy.canUserRead(project, "never-seen"));
        ClaimPolicy.Settings settings = new ClaimPolicy.Settings(false, false, false, false, true);
        try (ACLContext ignored = ACL.as2(User.getById(CURRENT, false).impersonate2())) {
            assertEquals(ClaimPolicy.Outcome.REFUSED_ASSIGNEE_CANNOT_READ, ClaimPolicy.decideClaim(settings,
                    new ClaimPolicy.ClaimState(false, null, null, false, null), CURRENT,
                    new ClaimPolicy.ClaimRequest(REMOVED, null, true, false),
                    ClaimPolicy.currentAccess(project)).outcome());
        }
    }
}
