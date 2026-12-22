package hudson.plugins.claim;

import hudson.Launcher;
import hudson.matrix.MatrixAggregator;
import hudson.matrix.MatrixBuild;
import hudson.model.BuildListener;
import hudson.model.Result;

import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Makes the parent build of a multi-configuration project claimable.
 * <p>
 * Publishers only run on the configuration builds of a multi-configuration project, so without this aggregator only
 * the failing configurations get a {@link ClaimBuildAction}. The parent build gets its own, independent claim: claiming
 * it does not claim its configurations, and claiming a configuration does not claim the parent.
 */
class ClaimMatrixAggregator extends MatrixAggregator {

    private static final Logger LOGGER = Logger.getLogger("claim-plugin");

    ClaimMatrixAggregator(MatrixBuild build, Launcher launcher, BuildListener listener) {
        super(build, launcher, listener);
    }

    @Override
    public boolean endBuild() {
        Result result = build.getResult();
        if (result != null && result.isWorseThan(Result.SUCCESS) && build.getAction(ClaimBuildAction.class) == null) {
            try {
                ClaimPublisher.addClaimBuildAction(build);
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Exception adding claim to failed multi-configuration build. Ignoring.", e);
            }
        }
        return true;
    }
}
