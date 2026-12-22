package hudson.plugins.claim;

import hudson.matrix.MatrixBuild;
import hudson.matrix.MatrixRun;
import hudson.model.Result;
import hudson.model.Run;

import java.util.ArrayList;
import java.util.List;

/**
 * The claim column of a multi-configuration (matrix) build.
 * <p>
 * The matrix-project plugin is an optional dependency: this class is the only part of the claim column that refers to
 * its classes, and {@link ClaimColumn} only uses it once it has checked that the plugin is active. Loading this class
 * without the plugin would fail, the JVM resolving the matrix classes it refers to when verifying it.
 */
final class ClaimColumnMatrixSupport {

    private ClaimColumnMatrixSupport() {
    }

    static boolean isMatrixBuild(Run<?, ?> run) {
        return run instanceof MatrixBuild;
    }

    /**
     * The claim of the parent build first, as it is independent of the claims of its configurations, then the
     * claims of the failing configurations.
     */
    static List<ClaimColumnInformation> getColumnInformation(Run<?, ?> run) {
        List<ClaimColumnInformation> result = new ArrayList<>();
        MatrixBuild matrixBuild = (MatrixBuild) run;

        ClaimBuildAction parentAction = ClaimUtils.getBuildAction(matrixBuild, true);
        if (parentAction != null) {
            ClaimColumnInformation holder = new ClaimColumnInformation();
            holder.setClaim(parentAction);
            result.add(holder);
        }

        for (MatrixRun combination : matrixBuild.getRuns()) {
            ClaimBuildAction action = ClaimUtils.getBuildAction(combination, true);
            if (action != null) {
                Result runResult = combination.getResult();
                if (runResult != null && runResult.isWorseThan(Result.SUCCESS)) {
                    ClaimColumnInformation holder = new ClaimColumnInformation();
                    holder.setClaim(action);
                    holder.setMatrix(true);
                    holder.setCombinationName(combination.getParent().getCombination().toString() + ": ");
                    result.add(holder);
                }
            }
        }
        return result;
    }
}
