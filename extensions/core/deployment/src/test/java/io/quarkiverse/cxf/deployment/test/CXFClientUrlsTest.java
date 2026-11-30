package io.quarkiverse.cxf.deployment.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.cxf.CXFClientUrls;
import io.quarkiverse.cxf.CxfClientConfig;
import io.quarkiverse.cxf.CxfConfig;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Tests of {@link CXFClientUrls#requireEndpointUrl(CxfClientConfig, String, String, String)} and
 * {@link CXFClientUrls#requireEndpointUrl(CxfClientConfig, String, String)} against {@link CXFClientUrls} instances
 * created by the test methods.
 * A running application is needed only as a source of {@link CxfClientConfig} instances and of the configuration for
 * expanding the property expressions.
 * The parts of {@link CXFClientUrls} that do not require any configuration are tested in
 * {@code io.quarkiverse.cxf.CXFClientUrlsTest}.
 */
public class CXFClientUrlsTest {

    private static final String SEI = "org.acme.HelloService";
    private static final String HELLO_URL = "https://example.org/hello";
    private static final String HI_URL = "https://example.org/hi";
    private static final String CONFIGURED_URL = "https://configured.example.org/hello";

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addAsResource(
                            new StringAsset(
                                    """
                                            quarkus.cxf.client.configured.client-endpoint-url = https://configured.example.org/hello
                                            test.base.url = https://example.org
                                            test.secret = s3cr3t
                                            """),
                            "application.properties"));

    @Inject
    CxfConfig cxfConfig;

    /** A client having {@code client-endpoint-url} set to {@link #CONFIGURED_URL} */
    private CxfClientConfig configured;
    /** A client without {@code client-endpoint-url} */
    private CxfClientConfig notConfigured;

    @BeforeEach
    void beforeEach() {
        configured = cxfConfig.getClient("configured");
        notConfigured = cxfConfig.getClient("notConfigured");
    }

    @Test
    void clientConfigs() {
        assertThat(configured.clientEndpointUrl()).contains(CONFIGURED_URL);
        assertThat(notConfigured.clientEndpointUrl()).isEmpty();
    }

    @Test
    void clientEndpointUrlTakesPrecedence() {
        /* The values of @CXFClient.url() are not evaluated at all, if client-endpoint-url is set */
        final CXFClientUrls urls = new CXFClientUrls(Map.of(
                "configured", List.of(HELLO_URL, HI_URL, "${test.not.defined}")));

        assertThat(urls.requireEndpointUrl(configured, "configured", SEI)).isEqualTo(CONFIGURED_URL);
        assertThat(urls.requireEndpointUrl(configured, "configured", SEI, "")).isEqualTo(CONFIGURED_URL);
        assertThat(urls.requireEndpointUrl(configured, "configured", SEI, HELLO_URL)).isEqualTo(CONFIGURED_URL);
        assertThat(urls.requireEndpointUrl(configured, "configured", SEI, "${test.not.defined.either}"))
                .isEqualTo(CONFIGURED_URL);
    }

    @Test
    void literalUrl() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of("client", List.of(HELLO_URL)));

        assertThat(urls.requireEndpointUrl(notConfigured, "client", SEI)).isEqualTo(HELLO_URL);
        assertThat(urls.requireEndpointUrl(notConfigured, "client", SEI, HELLO_URL)).isEqualTo(HELLO_URL);
    }

    @Test
    void injectionPointNotFoundAtBuildTime() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of());

        assertThat(urls.requireEndpointUrl(notConfigured, "client", SEI, HELLO_URL)).isEqualTo(HELLO_URL);
        /* Without the injection point, there is no URL */
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "client", SEI))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(notSpecifiedMessage("client", "quarkus.cxf.client.client.client-endpoint-url"));
    }

    @Test
    void expression() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of(
                "expression", List.of("${test.base.url}/hello"),
                "default", List.of("${test.not.defined:https://default.example.org}/hello")));

        assertThat(urls.requireEndpointUrl(notConfigured, "expression", SEI)).isEqualTo(HELLO_URL);
        assertThat(urls.requireEndpointUrl(notConfigured, "expression", SEI, "${test.base.url}/hello"))
                .isEqualTo(HELLO_URL);
        assertThat(urls.requireEndpointUrl(notConfigured, "default", SEI))
                .isEqualTo("https://default.example.org/hello");
    }

    @Test
    void notSpecified() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of("empty", List.of("")));
        final String message = notSpecifiedMessage("empty", "quarkus.cxf.client.empty.client-endpoint-url");

        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "empty", SEI))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "empty", SEI, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "unknown", SEI, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(notSpecifiedMessage("unknown", "quarkus.cxf.client.unknown.client-endpoint-url"));
    }

    @Test
    void clientNameQuoted() {
        /* The client name of a client injected without a name can be the class name of its SEI */
        final CXFClientUrls urls = new CXFClientUrls(Map.of());

        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, SEI, SEI))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(notSpecifiedMessage(SEI, "quarkus.cxf.client.\"" + SEI + "\".client-endpoint-url"));
    }

    @Test
    void conflict() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of("conflict", List.of(HI_URL, HELLO_URL)));
        final String message = conflictMessage("conflict", "\"" + HELLO_URL + "\", \"" + HI_URL + "\"");

        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "conflict", SEI))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "conflict", SEI, HELLO_URL))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
    }

    @Test
    void conflictWithInjectionPoint() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of("client", List.of(HELLO_URL)));

        /* An injection point that was not found at build time specifies another URL */
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "client", SEI, HI_URL))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(conflictMessage("client", "\"" + HELLO_URL + "\", \"" + HI_URL + "\""));
        /* An injection point not specifying any URL is compared as an empty string */
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "client", SEI, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(conflictMessage("client", "\"\", \"" + HELLO_URL + "\""));
        /* The raw values are compared: ${test.base.url}/hello expands to HELLO_URL */
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "client", SEI, "${test.base.url}/hello"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(conflictMessage("client", "\"${test.base.url}/hello\", \"" + HELLO_URL + "\""));
    }

    @Test
    void expressionCannotBeExpanded() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of("undefined", List.of("${test.secret}/${test.not.defined}")));

        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "undefined", SEI))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Cannot create the client undefined for the service interface " + SEI
                        + ", because quarkus.cxf.client.undefined.client-endpoint-url is not set"
                        + " and @CXFClient(url = \"${test.secret}/${test.not.defined}\") cannot be expanded:"
                        + " test.not.defined is not available in the application configuration"
                        + " and the expression ${test.not.defined} has no default value")
                /* Only the raw values may appear in the message */
                .message().doesNotContain("s3cr3t");
    }

    @Test
    void expandsToEmptyString() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of(
                "empty", List.of("${test.not.defined:}"),
                "blank", List.of(" ")));

        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "empty", SEI))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(expandsToEmptyMessage("empty", "${test.not.defined:}"));
        assertThatThrownBy(() -> urls.requireEndpointUrl(notConfigured, "blank", SEI))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(expandsToEmptyMessage("blank", " "));
    }

    private static String notSpecifiedMessage(String clientName, String option) {
        return "Cannot create the client " + clientName + " for the service interface " + SEI
                + ", because " + option + " is not set"
                + " and the url attribute of @CXFClient is not specified either;"
                + " set " + option + " or the url attribute of @CXFClient"
                + " to the URL of the remote service endpoint";
    }

    private static String conflictMessage(String clientName, String quotedUrls) {
        final String option = "quarkus.cxf.client." + clientName + ".client-endpoint-url";
        return "Cannot create the client " + clientName + " for the service interface " + SEI
                + ", because " + option + " is not set"
                + " and the injection points of that client specify different values of the url attribute of @CXFClient: "
                + quotedUrls
                + "; either set " + option + " or specify the same value of the url attribute of @CXFClient"
                + " on all injection points of the client " + clientName;
    }

    private static String expandsToEmptyMessage(String clientName, String rawUrl) {
        final String option = "quarkus.cxf.client." + clientName + ".client-endpoint-url";
        return "Cannot create the client " + clientName + " for the service interface " + SEI
                + ", because " + option + " is not set"
                + " and @CXFClient(url = \"" + rawUrl + "\") expands to an empty string;"
                + " set " + option + " or the url attribute of @CXFClient"
                + " to the URL of the remote service endpoint";
    }
}
