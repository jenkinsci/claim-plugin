package hudson.plugins.claim;

import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.User;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.junit.JUnitResultArchiver;
import hudson.tasks.junit.TestResultAction;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.io.IOException;
import java.util.Date;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rendering of the claim of a failed test in the test results table of a build.
 */
@WithJenkins
class ClaimTestResultsTableTest {

    private static final String CLAIM_ICON = ".//*[local-name()='svg' and contains(@class,'medkit-outline')]";

    private JenkinsRule j;
    private FreeStyleBuild build;

    @BeforeEach
    void setUp(JenkinsRule j) throws Exception {
        this.j = j;
        java.util.logging.Logger.getLogger("org.htmlunit").setLevel(java.util.logging.Level.SEVERE);
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        User.getById("alice", true).setFullName("Alice Owner");
        User.getById("bob", true).setFullName("Bob <b>Builder</b> & Co");

        FreeStyleProject project = j.createFreeStyleProject("web-app");
        project.getBuildersList().add(new FailingTestsBuilder());
        JUnitResultArchiver archiver = new JUnitResultArchiver("report.xml");
        archiver.setTestDataPublishers(List.of(new ClaimTestDataPublisher(true)));
        project.getPublishersList().add(archiver);
        build = j.buildAndAssertStatus(hudson.model.Result.UNSTABLE, project);
    }

    private void claim(String testName, String claimer, String reason) {
        for (CaseResult result : build.getAction(TestResultAction.class).getResult().getFailedTests()) {
            if (result.getName().equals(testName)) {
                User user = User.getById(claimer, false);
                result.getTestAction(ClaimTestAction.class).claim(user, reason, user, new Date(), true, false, false);
                return;
            }
        }
        throw new AssertionError("no such failed test " + testName);
    }

    private HtmlPage reportAs(String viewer) throws Exception {
        return j.createWebClient().login(viewer).goTo("job/web-app/1/testReport/");
    }

    private static DomElement rowOf(HtmlPage page, String testName) {
        List<?> rows = page.getByXPath("//table[@id='failedtestresult']//tr[td[@data='pkg.SampleTest." + testName + "']]");
        assertEquals(1, rows.size(), "row of " + testName);
        return (DomElement) rows.get(0);
    }

    private static DomElement claimIcon(DomElement row) {
        List<?> icons = row.getByXPath(CLAIM_ICON);
        assertTrue(icons.size() <= 1, "at most one claim icon per row");
        return icons.isEmpty() ? null : (DomElement) icons.get(0);
    }

    @Test
    void claimedByOtherShowsWhoAndWhyInTheTooltip() throws Exception {
        claim("flaky", "alice", "flaky on Windows");

        DomElement icon = claimIcon(rowOf(reportAs("bob"), "flaky"));

        assertNotNull(icon);
        assertEquals("Claimed by Alice Owner: flaky on Windows", icon.getAttribute("tooltip"));
    }

    @Test
    void claimedByYouWithoutReasonShowsOnlyWho() throws Exception {
        claim("flaky", "alice", null);

        DomElement icon = claimIcon(rowOf(reportAs("alice"), "flaky"));

        assertNotNull(icon);
        assertEquals("Claimed by you", icon.getAttribute("tooltip"));
    }

    @Test
    void accessibleTextIsKept() throws Exception {
        claim("flaky", "alice", "flaky on Windows");

        DomElement row = rowOf(reportAs("bob"), "flaky");

        List<?> hidden = row.getByXPath(".//span[contains(@class,'jenkins-visually-hidden')]");
        assertEquals(1, hidden.size());
        assertEquals("Claimed by Alice Owner: flaky on Windows", ((DomElement) hidden.get(0)).getTextContent());
    }

    @Test
    void userTextIsEscapedInTheMarkup() throws Exception {
        claim("flaky", "bob", "<img src=x onerror=alert(1)> & \"quoted\"");

        HtmlPage page = reportAs("alice");
        DomElement icon = claimIcon(rowOf(page, "flaky"));

        // the tooltip is plain text: the attribute value is the literal text, not markup
        assertNotNull(icon);
        assertEquals("Claimed by Bob <b>Builder</b> & Co: <img src=x onerror=alert(1)> & \"quoted\"",
                icon.getAttribute("tooltip"));
        String xml = rowOf(page, "flaky").asXml();
        assertTrue(!xml.contains("<img src=x"), "no injected element");
        assertThat(xml, containsString("&lt;img src=x onerror=alert(1)>"));
    }

    @Test
    void unclaimedTestsHaveNoClaimIcon() throws Exception {
        claim("flaky", "alice", "flaky on Windows");

        HtmlPage page = reportAs("bob");

        assertTrue(claimIcon(rowOf(page, "untouched")) == null);
    }

    @Test
    void badgeIsWrappedInTheCellOfTheClaimedTestOnly() throws Exception {
        claim("flaky", "alice", "flaky on Windows");

        HtmlPage page = reportAs("bob");
        DomElement claimedRow = rowOf(page, "flaky");
        DomElement unclaimedRow = rowOf(page, "untouched");

        // the wrapper is a direct child of the name cell, next to the name row, and holds the icon
        assertEquals(1, claimedRow.getByXPath("./td/span[@class='claim-test-badge']/*[local-name()='svg']").size());
        assertEquals(1, claimedRow.getByXPath("./td/a[contains(@class,'jp-table-row')]").size());
        assertEquals(0, unclaimedRow.getByXPath(".//*[contains(@class,'claim-test-badge')]").size());
        // the stylesheet that places the badge on the line of the name is loaded with the badge
        assertEquals(1, page.getByXPath("//link[contains(@href,'ClaimTestAction/badge-resource.css')]").size());
    }

    @Test
    void stylesheetIsServedAndTargetsOnlyTheClaimBadge() throws Exception {
        HtmlPage page = reportAs("bob");
        // no claim: the stylesheet is not even referenced
        assertEquals(0, page.getByXPath("//link[contains(@href,'ClaimTestAction/badge-resource.css')]").size());

        claim("flaky", "alice", null);
        String href = ((DomElement) reportAs("bob").getByXPath("//link[contains(@href,'badge-resource.css')]").get(0))
                .getAttribute("href");
        String css = j.createWebClient().goTo(href.replaceFirst("^/[^/]*/", "").replaceFirst("^/", ""), "text/css")
                .getWebResponse().getContentAsString();
        assertThat(css, containsString("td:has(> .claim-test-badge)"));
        assertThat(css, containsString("position: absolute"));
    }

    private static final class FailingTestsBuilder extends org.jvnet.hudson.test.TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> b, Launcher launcher, BuildListener listener)
                throws IOException, InterruptedException {
            b.getWorkspace().child("report.xml").write(
                    "<testsuite name='pkg.SampleTest' tests='2' failures='2'>"
                            + "<testcase classname='pkg.SampleTest' name='flaky' time='0.1'>"
                            + "<failure message='synthetic failure'>synthetic failure</failure></testcase>"
                            + "<testcase classname='pkg.SampleTest' name='untouched' time='0.1'>"
                            + "<failure message='synthetic failure'>synthetic failure</failure></testcase>"
                            + "</testsuite>", "UTF-8");
            return true;
        }
    }
}
