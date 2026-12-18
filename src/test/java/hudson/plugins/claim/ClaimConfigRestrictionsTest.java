package hudson.plugins.claim;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Persistence and form binding of the claim restriction settings.
 */
@WithJenkins
class ClaimConfigRestrictionsTest {

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule j) {
        this.j = j;
    }

    private static void assertAllRestrictions(ClaimConfig config, boolean expected) {
        assertEquals(expected, config.isProtectExistingClaims());
        assertEquals(expected, config.isProtectedClaimsReasonEditable());
        assertEquals(expected, config.isSelfClaimOnly());
        assertEquals(expected, config.isSelfClaimOnlyIncludesOwners());
        assertEquals(expected, config.isAssigneesMustReadJob());
    }

    private static void assertEquals(boolean expected, boolean actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }

    @Test
    void restrictionsAreOffByDefault() {
        assertAllRestrictions(ClaimConfig.get(), false);
    }

    @Test
    void restrictionsSurviveAConfigurationRoundtrip() throws Exception {
        ClaimConfig config = ClaimConfig.get();
        config.setProtectExistingClaims(true);
        config.setProtectedClaimsReasonEditable(true);
        config.setSelfClaimOnly(true);
        config.setSelfClaimOnlyIncludesOwners(true);
        config.setAssigneesMustReadJob(true);
        j.configRoundtrip();
        assertAllRestrictions(ClaimConfig.get(), true);
    }

    @Test
    void disabledRestrictionsSurviveAConfigurationRoundtrip() throws Exception {
        j.configRoundtrip();
        assertAllRestrictions(ClaimConfig.get(), false);
    }

    @Test
    void parentOptionsCanBeEnabledAlone() throws Exception {
        ClaimConfig config = ClaimConfig.get();
        config.setProtectExistingClaims(true);
        config.setSelfClaimOnly(true);
        j.configRoundtrip();
        config = ClaimConfig.get();
        assertTrue(config.isProtectExistingClaims());
        assertFalse(config.isProtectedClaimsReasonEditable());
        assertTrue(config.isSelfClaimOnly());
        assertFalse(config.isSelfClaimOnlyIncludesOwners());
        assertFalse(config.isAssigneesMustReadJob());
    }

    @Test
    void restrictionsArePersisted() throws Exception {
        ClaimConfig config = ClaimConfig.get();
        config.setProtectExistingClaims(true);
        config.setAssigneesMustReadJob(true);
        config.save();
        ClaimConfig reloaded = new ClaimConfig();
        assertTrue(reloaded.isProtectExistingClaims());
        assertFalse(reloaded.isSelfClaimOnly());
        assertTrue(reloaded.isAssigneesMustReadJob());
    }

    @Test
    void existingConfigurationWithoutRestrictionsLoadsWithRestrictionsOff() throws Exception {
        File file = new File(j.jenkins.getRootDir(), ClaimConfig.class.getName() + ".xml");
        Files.writeString(file.toPath(), "<?xml version='1.1' encoding='UTF-8'?>\n"
                + "<hudson.plugins.claim.ClaimConfig>\n"
                + "  <sendEmails>true</sendEmails>\n"
                + "  <sendEmailsForStickyFailures>false</sendEmailsForStickyFailures>\n"
                + "  <stickyByDefault>true</stickyByDefault>\n"
                + "  <propagateToFollowingBuildsByDefault>false</propagateToFollowingBuildsByDefault>\n"
                + "  <sortUsersByFullName>false</sortUsersByFullName>\n"
                + "  <emailDisplayedForAssigneesList>false</emailDisplayedForAssigneesList>\n"
                + "  <allowUsersToConfigureEmailPreferences>false</allowUsersToConfigureEmailPreferences>\n"
                + "</hudson.plugins.claim.ClaimConfig>\n", StandardCharsets.UTF_8);
        ClaimConfig loaded = new ClaimConfig();
        assertTrue(loaded.getSendEmails(), "the file was not loaded");
        assertAllRestrictions(loaded, false);
    }
}
