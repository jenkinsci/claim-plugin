package hudson.plugins.claim;

import hudson.plugins.claim.ClaimPolicy.Access;
import hudson.plugins.claim.ClaimPolicy.Action;
import hudson.plugins.claim.ClaimPolicy.ClaimRequest;
import hudson.plugins.claim.ClaimPolicy.ClaimState;
import hudson.plugins.claim.ClaimPolicy.Decision;
import hudson.plugins.claim.ClaimPolicy.Outcome;
import hudson.plugins.claim.ClaimPolicy.Settings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Decision matrix of {@link ClaimPolicy}, without Jenkins. Permission resolution against a real Jenkins is covered by
 * {@link ClaimRestrictionsTest}.
 */
class ClaimPolicyTest {

    private static final String ASSIGNEE = "alice";
    private static final String CLAIMER = "bob";
    private static final String READER = "carol";
    private static final String OWNER = "olivia";
    private static final String ADMIN = "admin";
    private static final String OUTSIDER = "oscar";

    /** Users who have Item/Configure on the job (administrators imply it). */
    private static final Set<String> JOB_OWNERS = Set.of(OWNER, ADMIN);
    /** Users who can read the job. */
    private static final Set<String> READERS = Set.of(ASSIGNEE, CLAIMER, READER, OWNER, ADMIN);

    private static final ClaimState UNCLAIMED = new ClaimState(false, null, null, false, "old reason");
    private static final ClaimState CLAIMED = new ClaimState(true, ASSIGNEE, CLAIMER, true, "reason");

    private static final Settings OFF = Settings.NONE;
    private static final Settings PROTECT = new Settings(true, false, false, false, false);
    private static final Settings PROTECT_REASON = new Settings(true, true, false, false, false);
    private static final Settings SELF_ONLY = new Settings(false, false, true, false, false);
    private static final Settings SELF_ONLY_OWNERS = new Settings(false, false, true, true, false);
    private static final Settings MUST_READ = new Settings(false, false, false, false, true);
    private static final Settings PROTECT_AND_SELF_ONLY = new Settings(true, false, true, false, false);

    private static Access access(String user) {
        return new Access() {
            @Override
            public boolean isJobOwner() {
                return user != null && JOB_OWNERS.contains(user);
            }

            @Override
            public boolean canRead(String userId) {
                return READERS.contains(userId);
            }
        };
    }

    private static ClaimRequest request(String assignee) {
        return new ClaimRequest(assignee, "new reason", true, false);
    }

    private static Decision claim(Settings settings, ClaimState state, String user, ClaimRequest request) {
        return ClaimPolicy.decideClaim(settings, state, user, request, access(user));
    }

    private static Decision drop(Settings settings, ClaimState state, String user) {
        return ClaimPolicy.decideDrop(settings, state, user, access(user));
    }

    // ---- classification

    @Test
    void classifiesRequests() {
        assertEquals(Action.NEW_CLAIM, ClaimPolicy.classify(UNCLAIMED, READER, request(READER)));
        assertEquals(Action.CLAIM_FOR_OTHER, ClaimPolicy.classify(UNCLAIMED, READER, request(ASSIGNEE)));
        assertEquals(Action.EDIT_OWN, ClaimPolicy.classify(CLAIMED, ASSIGNEE, request(ASSIGNEE)));
        assertEquals(Action.CLAIM_FOR_OTHER, ClaimPolicy.classify(CLAIMED, ASSIGNEE, request(READER)));
        assertEquals(Action.TAKE_OVER, ClaimPolicy.classify(CLAIMED, READER, request(READER)));
        assertEquals(Action.REASSIGN, ClaimPolicy.classify(CLAIMED, READER, request(CLAIMER)));
        assertEquals(Action.REASON_EDIT, ClaimPolicy.classify(CLAIMED, READER, request(ASSIGNEE)));
    }

    @Test
    void reasonEditIsAReassignWhenSomethingElseChanges() {
        // assignee unchanged, but stickiness changed
        assertEquals(Action.REASSIGN,
                ClaimPolicy.classify(CLAIMED, READER, new ClaimRequest(ASSIGNEE, "new reason", false, false)));
        // propagation requested
        assertEquals(Action.REASSIGN,
                ClaimPolicy.classify(CLAIMED, READER, new ClaimRequest(ASSIGNEE, "new reason", true, true)));
        // assignee changed
        assertEquals(Action.REASSIGN,
                ClaimPolicy.classify(CLAIMED, READER, new ClaimRequest(CLAIMER, "new reason", true, false)));
        // nothing changed at all: re-claim for the same assignee
        assertEquals(Action.REASSIGN,
                ClaimPolicy.classify(CLAIMED, READER, new ClaimRequest(ASSIGNEE, "reason", true, false)));
    }

    @Test
    void emptyAndMissingReasonsAreTheSame() {
        ClaimState noReason = new ClaimState(true, ASSIGNEE, CLAIMER, true, "");
        assertEquals(Action.REASSIGN,
                ClaimPolicy.classify(noReason, READER, new ClaimRequest(ASSIGNEE, null, true, false)));
    }

    // ---- everything off: unchanged behaviour

    @ParameterizedTest
    @ValueSource(strings = {ASSIGNEE, CLAIMER, READER, OWNER, ADMIN})
    void everythingIsAllowedWhenSettingsAreOff(String user) {
        assertEquals(Outcome.ALLOWED, claim(OFF, UNCLAIMED, user, request(user)).outcome());
        assertEquals(Outcome.ALLOWED, claim(OFF, UNCLAIMED, user, request(OUTSIDER)).outcome());
        assertEquals(Outcome.ALLOWED, claim(OFF, CLAIMED, user, request(user)).outcome());
        assertEquals(Outcome.ALLOWED, claim(OFF, CLAIMED, user, request(OUTSIDER)).outcome());
        assertEquals(Outcome.ALLOWED, claim(OFF, CLAIMED, user, request(ASSIGNEE)).outcome());
        assertEquals(Outcome.ALLOWED, drop(OFF, CLAIMED, user).outcome());
        assertFalse(ClaimPolicy.isSelfClaimOnlyApplicable(OFF, access(user)));
        assertFalse(ClaimPolicy.isProtectedAgainst(OFF, CLAIMED, user, access(user)));
    }

    // ---- protect existing claims

    @ParameterizedTest
    @ValueSource(strings = {ASSIGNEE, CLAIMER, OWNER, ADMIN})
    void involvedUsersAndJobOwnersCanChangeProtectedClaims(String user) {
        for (Settings settings : new Settings[] {PROTECT, PROTECT_REASON}) {
            assertTrue(claim(settings, CLAIMED, user, request(user)).isAllowed());
            assertEquals(Outcome.ALLOWED, claim(settings, CLAIMED, user, request(READER)).outcome());
            assertEquals(Outcome.ALLOWED, drop(settings, CLAIMED, user).outcome());
            assertFalse(ClaimPolicy.isProtectedAgainst(settings, CLAIMED, user, access(user)));
        }
    }

    @Test
    void involvedOrOwnerReasonEditIsAFullClaim() {
        assertEquals(Outcome.ALLOWED, claim(PROTECT_REASON, CLAIMED, CLAIMER, request(ASSIGNEE)).outcome());
        assertEquals(Outcome.ALLOWED, claim(PROTECT_REASON, CLAIMED, OWNER, request(ASSIGNEE)).outcome());
    }

    @Test
    void unrelatedReaderCannotChangeProtectedClaim() {
        Decision takeOver = claim(PROTECT, CLAIMED, READER, request(READER));
        assertEquals(Action.TAKE_OVER, takeOver.action());
        assertEquals(Outcome.REFUSED_PROTECTED, takeOver.outcome());

        Decision reassign = claim(PROTECT, CLAIMED, READER, request(CLAIMER));
        assertEquals(Action.REASSIGN, reassign.action());
        assertEquals(Outcome.REFUSED_PROTECTED, reassign.outcome());

        Decision reasonEdit = claim(PROTECT, CLAIMED, READER, request(ASSIGNEE));
        assertEquals(Action.REASON_EDIT, reasonEdit.action());
        assertEquals(Outcome.REFUSED_PROTECTED, reasonEdit.outcome());

        assertEquals(Outcome.REFUSED_PROTECTED, drop(PROTECT, CLAIMED, READER).outcome());
        assertTrue(ClaimPolicy.isProtectedAgainst(PROTECT, CLAIMED, READER, access(READER)));
    }

    @Test
    void anonymousCannotDropProtectedClaim() {
        assertEquals(Outcome.REFUSED_PROTECTED, drop(PROTECT, CLAIMED, null).outcome());
        assertEquals(Outcome.ALLOWED, drop(OFF, CLAIMED, null).outcome());
    }

    @Test
    void protectionDoesNotAffectNewClaims() {
        assertEquals(Outcome.ALLOWED, claim(PROTECT, UNCLAIMED, READER, request(READER)).outcome());
        assertEquals(Outcome.ALLOWED, claim(PROTECT, UNCLAIMED, READER, request(ASSIGNEE)).outcome());
        assertEquals(Outcome.ALLOWED, drop(PROTECT, UNCLAIMED, READER).outcome());
        assertFalse(ClaimPolicy.isProtectedAgainst(PROTECT, UNCLAIMED, READER, access(READER)));
    }

    @Test
    void unrelatedReaderCanOnlyEditTheReasonWhenAllowed() {
        Decision reasonEdit = claim(PROTECT_REASON, CLAIMED, READER, request(ASSIGNEE));
        assertEquals(Outcome.REASON_ONLY, reasonEdit.outcome());
        assertTrue(reasonEdit.isAllowed());
        assertTrue(reasonEdit.isReasonOnly());

        // anything else stays refused
        assertEquals(Outcome.REFUSED_PROTECTED, claim(PROTECT_REASON, CLAIMED, READER, request(READER)).outcome());
        assertEquals(Outcome.REFUSED_PROTECTED, claim(PROTECT_REASON, CLAIMED, READER, request(CLAIMER)).outcome());
        assertEquals(Outcome.REFUSED_PROTECTED, drop(PROTECT_REASON, CLAIMED, READER).outcome());
    }

    @Test
    void reasonEditChangingAnythingElseIsRefused() {
        assertEquals(Outcome.REFUSED_PROTECTED, claim(PROTECT_REASON, CLAIMED, READER,
                new ClaimRequest(ASSIGNEE, "new reason", false, false)).outcome());
        assertEquals(Outcome.REFUSED_PROTECTED, claim(PROTECT_REASON, CLAIMED, READER,
                new ClaimRequest(ASSIGNEE, "new reason", true, true)).outcome());
        assertEquals(Outcome.REFUSED_PROTECTED, claim(PROTECT_REASON, CLAIMED, READER,
                new ClaimRequest(OWNER, "new reason", true, false)).outcome());
    }

    // ---- requests matching the current claim

    private static ClaimRequest unchanged() {
        return new ClaimRequest(ASSIGNEE, "reason", true, false);
    }

    @Test
    void unchangedRequestOnProtectedClaimIsANoChange() {
        for (Settings settings : new Settings[] {PROTECT, PROTECT_REASON}) {
            Decision decision = claim(settings, CLAIMED, READER, unchanged());
            assertEquals(Action.REASSIGN, decision.action());
            assertEquals(Outcome.NO_CHANGE, decision.outcome());
            assertTrue(decision.isAllowed());
            assertTrue(decision.isNoChange());
            assertFalse(decision.isReasonOnly());
            assertNull(decision.getMessage());
        }
    }

    @Test
    void unchangedRequestComparesEmptyAndMissingReasons() {
        ClaimState noReason = new ClaimState(true, ASSIGNEE, CLAIMER, true, null);
        assertEquals(Outcome.NO_CHANGE,
                claim(PROTECT, noReason, READER, new ClaimRequest(ASSIGNEE, "", true, false)).outcome());
        ClaimState emptyReason = new ClaimState(true, ASSIGNEE, CLAIMER, true, "");
        assertEquals(Outcome.NO_CHANGE,
                claim(PROTECT, emptyReason, READER, new ClaimRequest(ASSIGNEE, null, true, false)).outcome());
    }

    @ParameterizedTest
    @ValueSource(strings = {ASSIGNEE, CLAIMER, READER, OWNER, ADMIN})
    void unchangedRequestFollowsTheUsualPathWhenSettingsAreOff(String user) {
        Decision decision = claim(OFF, CLAIMED, user, unchanged());
        assertEquals(Outcome.ALLOWED, decision.outcome());
        assertFalse(decision.isNoChange());
    }

    @ParameterizedTest
    @ValueSource(strings = {ASSIGNEE, CLAIMER, OWNER, ADMIN})
    void unchangedRequestByInvolvedUsersOrJobOwnersFollowsTheUsualPath(String user) {
        Decision decision = claim(PROTECT, CLAIMED, user, unchanged());
        assertEquals(Outcome.ALLOWED, decision.outcome());
        assertFalse(decision.isNoChange());
    }

    @Test
    void requestChangingAnythingOnProtectedClaimIsStillRefused() {
        for (Settings settings : new Settings[] {PROTECT, PROTECT_REASON}) {
            assertEquals(Outcome.REFUSED_PROTECTED, claim(settings, CLAIMED, READER,
                    new ClaimRequest(ASSIGNEE, "reason", false, false)).outcome());
            assertEquals(Outcome.REFUSED_PROTECTED, claim(settings, CLAIMED, READER,
                    new ClaimRequest(ASSIGNEE, "reason", true, true)).outcome());
            assertEquals(Outcome.REFUSED_PROTECTED, claim(settings, CLAIMED, READER,
                    new ClaimRequest(CLAIMER, "reason", true, false)).outcome());
            assertEquals(Outcome.REFUSED_PROTECTED, claim(settings, CLAIMED, READER,
                    new ClaimRequest(READER, "reason", true, false)).outcome());
        }
        assertEquals(Outcome.REFUSED_PROTECTED, claim(PROTECT, CLAIMED, READER,
                new ClaimRequest(ASSIGNEE, "other reason", true, false)).outcome());
    }

    @Test
    void unchangedRequestIsNotANoChangeOnUnclaimedItems() {
        Settings all = new Settings(true, false, true, true, true);
        assertFalse(ClaimPolicy.isUnchanged(UNCLAIMED, new ClaimRequest(READER, "old reason", false, false)));
        assertEquals(Outcome.REFUSED_SELF_CLAIM_ONLY, claim(all, UNCLAIMED, READER,
                new ClaimRequest(ASSIGNEE, "old reason", false, false)).outcome());
    }

        // ---- self claim only

    @ParameterizedTest
    @ValueSource(strings = {ASSIGNEE, CLAIMER, READER})
    void regularUsersCanOnlyClaimForThemselves(String user) {
        assertEquals(Outcome.ALLOWED, claim(SELF_ONLY, UNCLAIMED, user, request(user)).outcome());
        Decision forOther = claim(SELF_ONLY, UNCLAIMED, user, request(OWNER));
        assertEquals(Action.CLAIM_FOR_OTHER, forOther.action());
        assertEquals(Outcome.REFUSED_SELF_CLAIM_ONLY, forOther.outcome());
        assertEquals(Outcome.REFUSED_SELF_CLAIM_ONLY, claim(SELF_ONLY, CLAIMED, user, request(OWNER)).outcome());
        assertTrue(ClaimPolicy.isSelfClaimOnlyApplicable(SELF_ONLY, access(user)));
    }

    @Test
    void selfClaimOnlyDoesNotAffectOwnClaimsAndTakeOver() {
        assertEquals(Outcome.ALLOWED, claim(SELF_ONLY, CLAIMED, ASSIGNEE, request(ASSIGNEE)).outcome());
        assertEquals(Outcome.ALLOWED, claim(SELF_ONLY, CLAIMED, READER, request(READER)).outcome());
        assertEquals(Outcome.ALLOWED, drop(SELF_ONLY, CLAIMED, READER).outcome());
    }

    @Test
    void selfClaimOnlyKeepsTheAssigneeOnReasonEdit() {
        assertEquals(Outcome.REASON_ONLY, claim(SELF_ONLY, CLAIMED, READER, request(ASSIGNEE)).outcome());
        assertEquals(Outcome.REASON_ONLY, claim(SELF_ONLY, CLAIMED, CLAIMER, request(ASSIGNEE)).outcome());
    }

    @ParameterizedTest
    @ValueSource(strings = {OWNER, ADMIN})
    void jobOwnersCanClaimForOthersUnlessIncluded(String user) {
        assertEquals(Outcome.ALLOWED, claim(SELF_ONLY, UNCLAIMED, user, request(READER)).outcome());
        assertEquals(Outcome.ALLOWED, claim(SELF_ONLY, CLAIMED, user, request(READER)).outcome());
        assertFalse(ClaimPolicy.isSelfClaimOnlyApplicable(SELF_ONLY, access(user)));

        assertEquals(Outcome.REFUSED_SELF_CLAIM_ONLY,
                claim(SELF_ONLY_OWNERS, UNCLAIMED, user, request(READER)).outcome());
        assertEquals(Outcome.REFUSED_SELF_CLAIM_ONLY,
                claim(SELF_ONLY_OWNERS, CLAIMED, user, request(READER)).outcome());
        assertEquals(Outcome.ALLOWED, claim(SELF_ONLY_OWNERS, UNCLAIMED, user, request(user)).outcome());
        assertTrue(ClaimPolicy.isSelfClaimOnlyApplicable(SELF_ONLY_OWNERS, access(user)));
    }

    @Test
    void includingOwnersHasNoEffectWithoutSelfClaimOnly() {
        Settings ownersOnly = new Settings(false, false, false, true, false);
        assertEquals(Outcome.ALLOWED, claim(ownersOnly, UNCLAIMED, READER, request(ASSIGNEE)).outcome());
    }

    @Test
    void protectionAppliesBeforeSelfClaimOnly() {
        assertEquals(Outcome.REFUSED_PROTECTED,
                claim(PROTECT_AND_SELF_ONLY, CLAIMED, READER, request(READER)).outcome());
        assertEquals(Outcome.REFUSED_SELF_CLAIM_ONLY,
                claim(PROTECT_AND_SELF_ONLY, CLAIMED, CLAIMER, request(READER)).outcome());
    }

    // ---- assignees must read the job

    @Test
    void assigneeMustReadTheJob() {
        Decision outsider = claim(MUST_READ, UNCLAIMED, READER, request(OUTSIDER));
        assertEquals(Outcome.REFUSED_ASSIGNEE_CANNOT_READ, outsider.outcome());
        assertEquals(Outcome.REFUSED_ASSIGNEE_CANNOT_READ, claim(MUST_READ, CLAIMED, READER,
                request(OUTSIDER)).outcome());
        assertEquals(Outcome.REFUSED_ASSIGNEE_CANNOT_READ, claim(MUST_READ, CLAIMED, ASSIGNEE,
                request(OUTSIDER)).outcome());
        assertEquals(Outcome.ALLOWED, claim(MUST_READ, UNCLAIMED, READER, request(ASSIGNEE)).outcome());
        assertEquals(Outcome.ALLOWED, claim(MUST_READ, CLAIMED, READER, request(CLAIMER)).outcome());
    }

    @Test
    void claimingForYourselfIsNeverCheckedForReading() {
        Access nobodyReads = new Access() {
            @Override
            public boolean isJobOwner() {
                return false;
            }

            @Override
            public boolean canRead(String userId) {
                return false;
            }
        };
        assertEquals(Outcome.ALLOWED,
                ClaimPolicy.decideClaim(MUST_READ, UNCLAIMED, READER, request(READER), nobodyReads).outcome());
        assertEquals(Outcome.ALLOWED,
                ClaimPolicy.decideClaim(MUST_READ, CLAIMED, READER, request(READER), nobodyReads).outcome());
    }

    @Test
    void uiChecksWithoutAssigneeSkipTheReadCheck() {
        assertEquals(Outcome.ALLOWED, ClaimPolicy.decide(Action.CLAIM_FOR_OTHER, MUST_READ, UNCLAIMED, READER,
                null, access(READER)).outcome());
    }

    // ---- messages

    @Test
    void refusalsHaveMessages() {
        assertNull(new Decision(Action.NEW_CLAIM, Outcome.ALLOWED).getMessage());
        assertNull(new Decision(Action.REASON_EDIT, Outcome.REASON_ONLY).getMessage());
        assertEquals("Only the assignee, the user who made the claim or job owners can change this claim.",
                new Decision(Action.DROP, Outcome.REFUSED_PROTECTED).getMessage());
        assertEquals("You can only claim for yourself.",
                new Decision(Action.CLAIM_FOR_OTHER, Outcome.REFUSED_SELF_CLAIM_ONLY).getMessage());
        assertEquals("This user cannot read the job.",
                new Decision(Action.CLAIM_FOR_OTHER, Outcome.REFUSED_ASSIGNEE_CANNOT_READ).getMessage());
    }
}
