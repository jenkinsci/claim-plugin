package hudson.plugins.claim.utils;

import org.htmlunit.ElementNotFoundException;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlForm;
import org.htmlunit.html.HtmlPage;
import org.jvnet.hudson.test.JenkinsRule;

import java.io.IOException;
import java.util.List;

/**
 * Helpers to drive the forms that the claim buttons open in a Jenkins dialog.
 */
public final class ClaimDialog {

    private static final int BACKGROUND_JAVASCRIPT_TIMEOUT_MILLIS = 5000;

    private ClaimDialog() {
    }

    /**
     * Clicks a button and waits for the asynchronous requests it triggers, such as the filling of the assignee list
     * of the dialog it opens.
     */
    public static void click(JenkinsRule.WebClient webClient, HtmlElement button) throws IOException {
        button.click();
        webClient.waitForBackgroundJavaScript(BACKGROUND_JAVASCRIPT_TIMEOUT_MILLIS);
    }

    /**
     * Returns the form of the given name that is shown in an open dialog, not the one waiting in a template.
     */
    public static HtmlForm form(HtmlPage page, String name) {
        List<HtmlForm> forms = page.getByXPath("//dialog[contains(@class, 'jenkins-dialog')]//form[@name='" + name + "']");
        if (forms.isEmpty()) {
            throw new ElementNotFoundException("form", "name", name);
        }
        return forms.get(0);
    }
}
