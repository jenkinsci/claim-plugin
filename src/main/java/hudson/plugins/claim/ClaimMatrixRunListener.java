package hudson.plugins.claim;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.matrix.MatrixBuild;
import hudson.model.Result;
import hudson.model.TaskListener;
import hudson.model.listeners.RunListener;

import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Makes the parent build of a multi-configuration (matrix) project claimable.
 * <p>
 * Publishers only run on the configuration builds of a multi-configuration project, so without this listener only
 * the failing configurations get a {@link ClaimBuildAction}. When the project has a {@link ClaimPublisher}, a failing
 * parent build gets its own, independent claim: claiming it does not claim its configurations, and claiming a
 * configuration does not claim the parent. Sticky claims carry over as for other builds.
 * <p>
 * The matrix-project plugin is an optional dependency: this extension is only loaded when it is installed.
 */
@Extension(optional = true)
public final class ClaimMatrixRunListener extends RunListener<MatrixBuild> {

    private static final Logger LOGGER = Logger.getLogger("claim-plugin");

    @Override
    public void onCompleted(MatrixBuild build, @NonNull TaskListener listener) {
        Result result = build.getResult();
        if (result == null || !result.isWorseThan(Result.SUCCESS)) {
            return;
        }
        if (build.getParent().getPublishersList().get(ClaimPublisher.class) == null) {
            return;
        }
        if (build.getAction(ClaimBuildAction.class) != null) {
            return;
        }
        try {
            ClaimPublisher.addClaimBuildAction(build);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Exception adding claim to failed multi-configuration build. Ignoring.", e);
        }
    }
}
