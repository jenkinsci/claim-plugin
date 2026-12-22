package hudson.plugins.claim;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.PluginWrapper;
import hudson.model.Job;
import hudson.model.Run;
import hudson.views.ListViewColumn;
import hudson.views.ListViewColumnDescriptor;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.StaplerRequest2;

import java.util.ArrayList;
import java.util.List;

public final class ClaimColumn extends ListViewColumn {

    @DataBoundConstructor
    public ClaimColumn() {
    }

    @Override
    public String getColumnCaption() {
        return Messages.ClaimColumn_ColumnCaption();
    }

    public List<ClaimColumnInformation> getAction(Job<?, ?> job) {
        List<ClaimColumnInformation> result = new ArrayList<>();
        Run<?, ?> run = job.getLastCompletedBuild();
        if (run != null) {
            if (isMatrixProjectActive() && ClaimColumnMatrixSupport.isMatrixBuild(run)) {
                // the parent claim first, then the claims of the failing configurations
                result.addAll(ClaimColumnMatrixSupport.getColumnInformation(run));
            } else {
                ClaimBuildAction action = ClaimUtils.getBuildAction(run, true);
                if (action != null) {
                    ClaimColumnInformation holder = new ClaimColumnInformation();
                    holder.setClaim(action);
                    result.add(holder);
                }
            }
        }
        return result;
    }

    /**
     * Whether the optional matrix-project plugin is installed and active, without loading any of its classes.
     */
    private static boolean isMatrixProjectActive() {
        PluginWrapper plugin = Jenkins.get().getPluginManager().getPlugin("matrix-project");
        return plugin != null && plugin.isActive();
    }

    public DescriptorImpl getDescriptor() {
        return (DescriptorImpl) Jenkins.get().getDescriptorOrDie(getClass());
    }

    @Extension
    public static class DescriptorImpl extends ListViewColumnDescriptor {
        @Override
        public ListViewColumn newInstance(StaplerRequest2 req,
                                          @NonNull JSONObject formData) throws FormException {
            return new ClaimColumn();
        }

        @NonNull
        @Override
        public String getDisplayName() {
            return Messages.ClaimColumn_DisplayName();
        }

        @Override
        public boolean shownByDefault() {
            return false;
        }

    }

}
