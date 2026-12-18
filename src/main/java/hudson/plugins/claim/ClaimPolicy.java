package hudson.plugins.claim;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.AccessControlled;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;
import org.springframework.security.core.Authentication;

import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Decides who may change a claim, according to the optional restrictions of the global {@link ClaimConfig}.
 *
 * <p>On shared instances, some administrators want claims to act as an ownership record: only the people involved in
 * a claim (or the job owners) should be able to change it. All the restrictions are opt-in and disabled by default.
 *
 * <p>The decision logic is kept free of Jenkins state: the current claim, the requested change, the settings and the
 * permissions are given as parameters. This class is used both by the web methods and by the Jelly helpers so that
 * what the UI offers and what the server accepts never disagree. Changes made by the plugin itself (sticky copies,
 * propagation to following builds) do not go through this class.
 */
@Restricted(NoExternalUse.class)
public final class ClaimPolicy {

    private static final Logger LOGGER = Logger.getLogger(ClaimPolicy.class.getName());

    private ClaimPolicy() {
    }

    /**
     * Kinds of change a user can request on a claim.
     */
    public enum Action {
        /** The item is not claimed, and the user claims it for themselves. */
        NEW_CLAIM,
        /** The user claims an item for another user (unclaimed item, or own claim given to someone else). */
        CLAIM_FOR_OTHER,
        /** The user edits a claim assigned to themselves, keeping themselves as assignee. */
        EDIT_OWN,
        /** The item is claimed by someone else, and the user claims it for themselves. */
        TAKE_OVER,
        /** The item is claimed by someone else, and the user assigns it to another user. */
        REASSIGN,
        /** The item is claimed by someone else, and only the reason is changed. */
        REASON_EDIT,
        /** The claim is dropped. */
        DROP
    }

    /**
     * Result of a decision.
     */
    public enum Outcome {
        /** The change is accepted as requested. */
        ALLOWED,
        /** Only the reason may be updated; assignee, claimer and claim date are kept. */
        REASON_ONLY,
        /**
         * The request matches the current claim, so there is nothing to apply. Only given instead of a refusal: a
         * request that would be accepted anyway follows the usual path.
         */
        NO_CHANGE,
        /** The claim is protected and the user is neither involved nor a job owner. */
        REFUSED_PROTECTED,
        /** The user can only claim for themselves. */
        REFUSED_SELF_CLAIM_ONLY,
        /** The requested assignee cannot read the job. */
        REFUSED_ASSIGNEE_CANNOT_READ
    }

    /**
     * Snapshot of the restriction settings.
     *
     * @param protectExistingClaims only involved users and job owners can change an existing claim
     * @param protectedClaimsReasonEditable anyone can edit the reason of a protected claim
     * @param selfClaimOnly users can only claim for themselves
     * @param selfClaimOnlyIncludesOwners the self claim restriction also applies to job owners
     * @param assigneesMustReadJob assignees other than the current user must be able to read the job
     */
    public record Settings(boolean protectExistingClaims, boolean protectedClaimsReasonEditable,
                           boolean selfClaimOnly, boolean selfClaimOnlyIncludesOwners,
                           boolean assigneesMustReadJob) {

        /** Settings with every restriction disabled. */
        public static final Settings NONE = new Settings(false, false, false, false, false);

        /**
         * Reads the settings from the global configuration.
         * @param config the global configuration
         * @return the settings
         */
        @NonNull
        public static Settings from(@NonNull ClaimConfig config) {
            return new Settings(config.isProtectExistingClaims(), config.isProtectedClaimsReasonEditable(),
                    config.isSelfClaimOnly(), config.isSelfClaimOnlyIncludesOwners(),
                    config.isAssigneesMustReadJob());
        }

        /**
         * Reads the settings from the current global configuration.
         * @return the settings
         */
        @NonNull
        public static Settings current() {
            ClaimConfig config = ClaimConfig.get();
            return config == null ? NONE : from(config);
        }
    }

    /**
     * Current state of a claim.
     *
     * @param claimed whether the item is claimed
     * @param claimedBy id of the assignee
     * @param assignedBy id of the user who made the claim
     * @param sticky whether the claim is sticky
     * @param reason the reason of the claim
     */
    public record ClaimState(boolean claimed, @CheckForNull String claimedBy, @CheckForNull String assignedBy,
                             boolean sticky, @CheckForNull String reason) {
    }

    /**
     * A change requested through the claim form.
     *
     * @param assignee id of the requested assignee
     * @param reason requested reason
     * @param sticky requested stickiness
     * @param propagate whether the claim should be propagated to following builds
     */
    public record ClaimRequest(@NonNull String assignee, @CheckForNull String reason, boolean sticky,
                               boolean propagate) {
    }

    /**
     * Permissions of the current user on the job owning the claim.
     */
    public interface Access {
        /**
         * Whether the current user is a job owner (Item/Configure on the job; Overall/Administer implies it).
         * @return true for job owners
         */
        boolean isJobOwner();

        /**
         * Whether the given user can read the job.
         * @param userId id of the user
         * @return true if the user can read the job, false if not or if the user cannot be resolved
         */
        boolean canRead(@NonNull String userId);
    }

    /**
     * A decision on a requested change.
     *
     * @param action the kind of change
     * @param outcome the result
     */
    public record Decision(@NonNull Action action, @NonNull Outcome outcome) {

        /**
         * Whether the change can go on (possibly restricted to the reason).
         * @return true if the change is accepted
         */
        public boolean isAllowed() {
            return outcome == Outcome.ALLOWED || outcome == Outcome.REASON_ONLY || outcome == Outcome.NO_CHANGE;
        }

        /**
         * Whether only the reason may be updated.
         * @return true if only the reason may be updated
         */
        public boolean isReasonOnly() {
            return outcome == Outcome.REASON_ONLY;
        }

        /**
         * Whether the request matches the current claim and nothing has to be applied.
         * @return true if the claim has to be left as it is
         */
        public boolean isNoChange() {
            return outcome == Outcome.NO_CHANGE;
        }

        /**
         * Human readable explanation of a refusal.
         * @return the localized message, or null if the change is accepted
         */
        @CheckForNull
        public String getMessage() {
            switch (outcome) {
                case REFUSED_PROTECTED:
                    return Messages.ClaimPolicy_Refused_Protected();
                case REFUSED_SELF_CLAIM_ONLY:
                    return Messages.ClaimPolicy_Refused_SelfClaimOnly();
                case REFUSED_ASSIGNEE_CANNOT_READ:
                    return Messages.ClaimPolicy_Refused_AssigneeCannotRead();
                default:
                    return null;
            }
        }
    }

    /**
     * Classifies a change requested through the claim form.
     * @param state current claim
     * @param currentUser id of the current user
     * @param request requested change
     * @return the kind of change
     */
    @NonNull
    public static Action classify(@NonNull ClaimState state, @NonNull String currentUser,
                                  @NonNull ClaimRequest request) {
        boolean forSelf = sameUser(currentUser, request.assignee());
        if (!state.claimed() || state.claimedBy() == null) {
            return forSelf ? Action.NEW_CLAIM : Action.CLAIM_FOR_OTHER;
        }
        if (sameUser(currentUser, state.claimedBy())) {
            return forSelf ? Action.EDIT_OWN : Action.CLAIM_FOR_OTHER;
        }
        if (forSelf) {
            return Action.TAKE_OVER;
        }
        if (sameUser(state.claimedBy(), request.assignee())
                && state.sticky() == request.sticky()
                && !request.propagate()
                && !Objects.equals(normalize(state.reason()), normalize(request.reason()))) {
            return Action.REASON_EDIT;
        }
        return Action.REASSIGN;
    }

    /**
     * Whether a request matches the current claim: same assignee, same stickiness, same reason (empty and missing
     * reasons being the same) and no propagation.
     * @param state current claim
     * @param request requested change
     * @return true if applying the request would not change the claim
     */
    public static boolean isUnchanged(@NonNull ClaimState state, @NonNull ClaimRequest request) {
        return state.claimed()
                && sameUser(state.claimedBy(), request.assignee())
                && state.sticky() == request.sticky()
                && !request.propagate()
                && Objects.equals(normalize(state.reason()), normalize(request.reason()));
    }

    /**
     * Decides on a change requested through the claim form.
     *
     * <p>A request that would be refused but that matches the current claim (for instance the claim form submitted
     * again without any modification) gets a {@link Outcome#NO_CHANGE} decision, so that it is simply ignored.
     * @param settings restriction settings
     * @param state current claim
     * @param currentUser id of the current user
     * @param request requested change
     * @param access permissions of the current user on the job
     * @return the decision
     */
    @NonNull
    public static Decision decideClaim(@NonNull Settings settings, @NonNull ClaimState state,
                                       @NonNull String currentUser, @NonNull ClaimRequest request,
                                       @NonNull Access access) {
        Action action = classify(state, currentUser, request);
        Decision decision = decide(action, settings, state, currentUser, request.assignee(), access);
        if (!decision.isAllowed() && isUnchanged(state, request)) {
            return new Decision(action, Outcome.NO_CHANGE);
        }
        return decision;
    }

    /**
     * Decides on dropping a claim.
     * @param settings restriction settings
     * @param state current claim
     * @param currentUser id of the current user, null for anonymous
     * @param access permissions of the current user on the job
     * @return the decision
     */
    @NonNull
    public static Decision decideDrop(@NonNull Settings settings, @NonNull ClaimState state,
                                      @CheckForNull String currentUser, @NonNull Access access) {
        return decide(Action.DROP, settings, state, currentUser, null, access);
    }

    /**
     * Decides on a given kind of change.
     * @param action the kind of change
     * @param settings restriction settings
     * @param state current claim
     * @param currentUser id of the current user, null for anonymous
     * @param assignee id of the requested assignee, or null if not known yet (UI checks)
     * @param access permissions of the current user on the job
     * @return the decision
     */
    @NonNull
    public static Decision decide(@NonNull Action action, @NonNull Settings settings, @NonNull ClaimState state,
                                  @CheckForNull String currentUser, @CheckForNull String assignee,
                                  @NonNull Access access) {
        Outcome outcome;
        switch (action) {
            case NEW_CLAIM:
            case EDIT_OWN:
                outcome = Outcome.ALLOWED;
                break;
            case CLAIM_FOR_OTHER:
                outcome = checkAssignment(settings, currentUser, assignee, access);
                break;
            case TAKE_OVER:
                outcome = checkProtection(settings, state, currentUser, access);
                break;
            case REASSIGN:
                outcome = checkProtection(settings, state, currentUser, access);
                if (outcome == Outcome.ALLOWED) {
                    outcome = checkAssignment(settings, currentUser, assignee, access);
                }
                break;
            case REASON_EDIT:
                outcome = decideReasonEdit(settings, state, currentUser, access);
                break;
            case DROP:
                outcome = state.claimed() ? checkProtection(settings, state, currentUser, access) : Outcome.ALLOWED;
                break;
            default:
                throw new IllegalArgumentException("Unexpected action " + action);
        }
        return new Decision(action, outcome);
    }

    private static Outcome decideReasonEdit(Settings settings, ClaimState state, String currentUser, Access access) {
        if (checkProtection(settings, state, currentUser, access) != Outcome.ALLOWED) {
            return settings.protectedClaimsReasonEditable() ? Outcome.REASON_ONLY : Outcome.REFUSED_PROTECTED;
        }
        if (isSelfClaimOnlyApplicable(settings, access)) {
            // the assignee is kept, so no new assignment is made in the name of the current user
            return Outcome.REASON_ONLY;
        }
        return checkReadable(settings, currentUser, state.claimedBy(), access);
    }

    private static Outcome checkProtection(Settings settings, ClaimState state, String currentUser,
                                           Access access) {
        if (!settings.protectExistingClaims() || isInvolved(state, currentUser) || access.isJobOwner()) {
            return Outcome.ALLOWED;
        }
        return Outcome.REFUSED_PROTECTED;
    }

    private static Outcome checkAssignment(Settings settings, String currentUser, String assignee, Access access) {
        if (isSelfClaimOnlyApplicable(settings, access)) {
            return Outcome.REFUSED_SELF_CLAIM_ONLY;
        }
        return checkReadable(settings, currentUser, assignee, access);
    }

    private static Outcome checkReadable(Settings settings, String currentUser, String assignee, Access access) {
        if (settings.assigneesMustReadJob() && assignee != null && !sameUser(currentUser, assignee)
                && !access.canRead(assignee)) {
            return Outcome.REFUSED_ASSIGNEE_CANNOT_READ;
        }
        return Outcome.ALLOWED;
    }

    /**
     * Whether the current user can only claim for themselves.
     * @param settings restriction settings
     * @param access permissions of the current user on the job
     * @return true if the user can only claim for themselves
     */
    public static boolean isSelfClaimOnlyApplicable(@NonNull Settings settings, @NonNull Access access) {
        return settings.selfClaimOnly() && (settings.selfClaimOnlyIncludesOwners() || !access.isJobOwner());
    }

    /**
     * Whether a user is involved in a claim, i.e. is its assignee or the user who made it.
     * @param state current claim
     * @param userId id of the user, null for anonymous
     * @return true if the user is involved
     */
    public static boolean isInvolved(@NonNull ClaimState state, @CheckForNull String userId) {
        return state.claimed() && userId != null
                && (sameUser(userId, state.claimedBy()) || sameUser(userId, state.assignedBy()));
    }

    /**
     * Whether the user can change the claim in any way other than the reason, from the protection point of view.
     * @param settings restriction settings
     * @param state current claim
     * @param currentUser id of the current user, null for anonymous
     * @param access permissions of the current user on the job
     * @return true if the claim is protected against the user
     */
    public static boolean isProtectedAgainst(@NonNull Settings settings, @NonNull ClaimState state,
                                             @CheckForNull String currentUser, @NonNull Access access) {
        return state.claimed() && checkProtection(settings, state, currentUser, access) != Outcome.ALLOWED;
    }

    private static String normalize(String reason) {
        return StringUtils.isEmpty(reason) ? null : reason;
    }

    static boolean sameUser(@CheckForNull String a, @CheckForNull String b) {
        if (a == null || b == null) {
            return false;
        }
        if (Jenkins.getInstanceOrNull() == null) {
            return a.equals(b);
        }
        return User.idStrategy().equals(a, b);
    }

    /**
     * Permissions of the current user on the given object.
     * @param context the job owning the claim; if null, the Jenkins root is used
     * @return the permissions
     */
    @NonNull
    public static Access currentAccess(@CheckForNull AccessControlled context) {
        final Authentication auth = Jenkins.getAuthentication2();
        final AccessControlled target = context == null ? Jenkins.get() : context;
        return new Access() {
            @Override
            public boolean isJobOwner() {
                return target.hasPermission2(auth, Item.CONFIGURE);
            }

            @Override
            public boolean canRead(@NonNull String userId) {
                return canUserRead(target, userId);
            }
        };
    }

    /**
     * Whether a user can read the given object. Users who cannot be resolved are considered as not able to read it.
     * @param target the object
     * @param userId id of the user
     * @return true if the user can read the object
     */
    static boolean canUserRead(@NonNull AccessControlled target, @NonNull String userId) {
        User user = User.getById(userId, false);
        if (user == null) {
            LOGGER.log(Level.FINE, "Unknown user {0}, considered as not able to read", userId);
            return false;
        }
        try {
            return target.getACL().hasPermission2(user.impersonate2(), Item.READ);
        } catch (RuntimeException e) {
            // typically UsernameNotFoundException when the user can no longer be found in the user directory
            LOGGER.log(Level.FINE, "Unable to resolve user " + userId + ", considered as not able to read", e);
            return false;
        }
    }
}
