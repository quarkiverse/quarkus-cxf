package io.quarkiverse.cxf.deployment.test;

import java.util.List;
import java.util.logging.LogRecord;

import javax.xml.namespace.QName;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.jws.WebMethod;
import jakarta.jws.WebService;

import org.apache.cxf.frontend.ClientProxy;
import org.apache.cxf.jaxws.JaxWsProxyFactoryBean;
import org.apache.cxf.transport.http.HTTPException;
import org.assertj.core.api.Assertions;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.cxf.CXFClientInfo;
import io.quarkiverse.cxf.CxfClientProducer.ClientFactoryCustomizer;
import io.quarkiverse.cxf.annotation.CXFClient;
import io.quarkiverse.cxf.deployment.test.otherns.HelloServiceOtherNamespaceImpl;
import io.quarkus.test.QuarkusExtensionTest;
import io.restassured.RestAssured;

/**
 * A client whose Service Endpoint Interface (SEI) does not specify any {@code serviceName}.
 * <p>
 * The service name is chosen by the server, so the client cannot derive it reliably from the SEI and has to find it in
 * the WSDL.
 * See https://github.com/quarkiverse/quarkus-cxf/issues/1925
 */
public class ClientWithoutServiceNameTest {

    private static final String NS = "http://test.deployment.cxf.quarkiverse.io/";
    private static final String OTHER_NS = "http://otherns.test.deployment.cxf.quarkiverse.io/";

    private static QName serviceName(HelloService client) {
        return ClientProxy.getClient(client).getEndpoint().getService().getName();
    }

    private static QName endpointName(HelloService client) {
        return ClientProxy.getClient(client).getEndpoint().getEndpointInfo().getName();
    }

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(HelloService.class, HelloServiceImpl.class, HelloServiceOtherNamespaceImpl.class,
                            EndpointNameCustomizer.class)
                    .addAsResource("client-without-service-name/ambiguous.wsdl")
                    .addAsResource("client-without-service-name/no-match.wsdl")
                    .addAsResource("client-without-service-name/two-ports.wsdl"))

            /* Services */
            .overrideConfigKey("quarkus.cxf.endpoint.\"/hello\".implementor", HelloServiceImpl.class.getName())
            .overrideConfigKey("quarkus.cxf.endpoint.\"/hello-other-ns\".implementor",
                    HelloServiceOtherNamespaceImpl.class.getName())

            /* WSDL served by the above service; the only service in it is named ClientWithoutServiceNameTest$HelloService */
            .overrideConfigKey("quarkus.cxf.client.liveWsdl.client-endpoint-url", "http://localhost:8081/services/hello")
            .overrideConfigKey("quarkus.cxf.client.liveWsdl.wsdl", "http://localhost:8081/services/hello?wsdl")

            /*
             * The implementation is in a package different from the SEI, so the service and the port type are in
             * different namespaces and the port type is defined in an imported WSDL document
             */
            .overrideConfigKey("quarkus.cxf.client.otherNamespace.client-endpoint-url",
                    "http://localhost:8081/services/hello-other-ns")
            .overrideConfigKey("quarkus.cxf.client.otherNamespace.wsdl", "http://localhost:8081/services/hello-other-ns?wsdl")

            /* No WSDL at all - the service name is not needed */
            .overrideConfigKey("quarkus.cxf.client.noWsdl.client-endpoint-url", "http://localhost:8081/services/hello")

            /* Two services bound to the HelloService port type */
            .overrideConfigKey("quarkus.cxf.client.ambiguous.client-endpoint-url", "http://localhost:8081/services/hello")
            .overrideConfigKey("quarkus.cxf.client.ambiguous.wsdl", "client-without-service-name/ambiguous.wsdl")

            /* Two services bound to the HelloService port type, but endpoint-name selects one of them */
            .overrideConfigKey("quarkus.cxf.client.ambiguousWithEndpointName.client-endpoint-url",
                    "http://localhost:8081/services/hello")
            .overrideConfigKey("quarkus.cxf.client.ambiguousWithEndpointName.wsdl",
                    "client-without-service-name/ambiguous.wsdl")
            .overrideConfigKey("quarkus.cxf.client.ambiguousWithEndpointName.endpoint-name", "BetaPort")

            /* Two services bound to the HelloService port type, a fully qualified endpoint name selects one of them */
            .overrideConfigKey("quarkus.cxf.client.qualifiedEndpointName.client-endpoint-url",
                    "http://localhost:8081/services/hello")
            .overrideConfigKey("quarkus.cxf.client.qualifiedEndpointName.wsdl",
                    "client-without-service-name/ambiguous.wsdl")
            .overrideConfigKey("quarkus.cxf.client.qualifiedEndpointName.endpoint-name", "AlphaPort")
            .overrideConfigKey("quarkus.cxf.client.qualifiedEndpointName.endpoint-namespace", NS)

            /*
             * endpoint-name selects FirstPort, but EndpointNameCustomizer sets SecondPort as the endpoint name,
             * which must not be overridden by the port found in the WSDL
             */
            .overrideConfigKey("quarkus.cxf.client.customizedEndpointName.client-endpoint-url",
                    "http://localhost:8081/services/hello")
            .overrideConfigKey("quarkus.cxf.client.customizedEndpointName.wsdl",
                    "client-without-service-name/two-ports.wsdl")
            .overrideConfigKey("quarkus.cxf.client.customizedEndpointName.endpoint-name", "FirstPort")

            /* No service bound to the HelloService port type */
            .overrideConfigKey("quarkus.cxf.client.noMatch.client-endpoint-url", "http://localhost:8081/services/hello")
            .overrideConfigKey("quarkus.cxf.client.noMatch.wsdl", "client-without-service-name/no-match.wsdl")

            /* The WSDL cannot be fetched */
            .overrideConfigKey("quarkus.cxf.client.wsdl404.client-endpoint-url", "http://localhost:8081/services/hello")
            .overrideConfigKey("quarkus.cxf.client.wsdl404.wsdl", "http://localhost:8081/services/no-such-service?wsdl")

            /*
             * The port found in the WSDL is passed to CXF as the endpoint name, so CXF does not need to guess it
             * and does not warn. See https://github.com/quarkiverse/quarkus-cxf/issues/2494
             */
            .setLogRecordPredicate(
                    r -> r.getLoggerName().startsWith("org.apache.cxf.frontend.AbstractWSDLBasedEndpointFactory"))
            .assertLogRecords(records -> {
                final List<String> messages = records.stream().map(LogRecord::getMessage).toList();
                Assertions.assertThat(messages).noneMatch(m -> m.contains("Could not find endpoint/port"));
            });

    /* Use Instance to avoid greedy initialization */
    @CXFClient("liveWsdl")
    Instance<HelloService> liveWsdl;

    @CXFClient("otherNamespace")
    Instance<HelloService> otherNamespace;

    @CXFClient("noWsdl")
    Instance<HelloService> noWsdl;

    @CXFClient("ambiguous")
    Instance<HelloService> ambiguous;

    @CXFClient("ambiguousWithEndpointName")
    Instance<HelloService> ambiguousWithEndpointName;

    @CXFClient("qualifiedEndpointName")
    Instance<HelloService> qualifiedEndpointName;

    @CXFClient("customizedEndpointName")
    Instance<HelloService> customizedEndpointName;

    @CXFClient("noMatch")
    Instance<HelloService> noMatch;

    @CXFClient("wsdl404")
    Instance<HelloService> wsdl404;

    @Test
    void liveWsdl() {
        final HelloService client = liveWsdl.get();
        Assertions.assertThat(client.hello("foo")).isEqualTo("Hello foo");
        Assertions.assertThat(serviceName(client))
                .isEqualTo(new QName(NS, "ClientWithoutServiceNameTest$HelloService"));
        Assertions.assertThat(endpointName(client)).isEqualTo(new QName(NS, "HelloServiceImplPort"));
    }

    @Test
    void otherNamespace() {
        /* Make sure that the port type is really defined in an imported WSDL document */
        final String wsdl = RestAssured.get("http://localhost:8081/services/hello-other-ns?wsdl").then().statusCode(200)
                .extract().body().asString();
        Assertions.assertThat(wsdl).contains("<wsdl:import").doesNotContain("<wsdl:portType");

        final HelloService client = otherNamespace.get();
        Assertions.assertThat(client.hello("foo")).isEqualTo("Hello from other namespace foo");
        Assertions.assertThat(serviceName(client).getNamespaceURI()).isEqualTo(OTHER_NS);
        Assertions.assertThat(endpointName(client)).isEqualTo(new QName(OTHER_NS, "HelloServiceOtherNamespaceImplPort"));
    }

    @Test
    void noWsdl() {
        Assertions.assertThat(noWsdl.get().hello("bar")).isEqualTo("Hello bar");
    }

    @Test
    void ambiguous() {
        Assertions.assertThatThrownBy(() -> ambiguous.get().hello("foo"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("quarkus.cxf.client.\"ambiguous\"")
                .hasMessageContaining("contains multiple services having a port of type {" + NS + "}HelloService")
                .hasMessageContaining("{" + NS + "}AlphaService")
                .hasMessageContaining("{" + NS + "}BetaService")
                .hasMessageContaining("Set quarkus.cxf.client.\"ambiguous\".endpoint-name");
    }

    @Test
    void ambiguousWithEndpointName() {
        final HelloService client = ambiguousWithEndpointName.get();
        Assertions.assertThat(client.hello("foo")).isEqualTo("Hello foo");
        Assertions.assertThat(serviceName(client)).isEqualTo(new QName(NS, "BetaService"));
        /* endpoint-namespace is not set, the namespace is taken from the service found in the WSDL */
        Assertions.assertThat(endpointName(client)).isEqualTo(new QName(NS, "BetaPort"));
    }

    @Test
    void qualifiedEndpointName() {
        final HelloService client = qualifiedEndpointName.get();
        Assertions.assertThat(client.hello("foo")).isEqualTo("Hello foo");
        Assertions.assertThat(serviceName(client)).isEqualTo(new QName(NS, "AlphaService"));
        Assertions.assertThat(endpointName(client)).isEqualTo(new QName(NS, "AlphaPort"));
    }

    @Test
    void customizedEndpointName() {
        final HelloService client = customizedEndpointName.get();
        Assertions.assertThat(client.hello("foo")).isEqualTo("Hello foo");
        Assertions.assertThat(serviceName(client)).isEqualTo(new QName(NS, "TwoPortsService"));
        Assertions.assertThat(endpointName(client)).isEqualTo(new QName(NS, "SecondPort"));
    }

    @Test
    void noMatch() {
        Assertions.assertThatThrownBy(() -> noMatch.get().hello("foo"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("quarkus.cxf.client.\"noMatch\"")
                .hasMessageContaining("contains no service having a port of type {" + NS + "}HelloService")
                .hasMessageContaining("Port types available in the WSDL: [{" + NS + "}OtherService]")
                .hasMessageContaining("name and targetNamespace attributes of the @WebService annotation on "
                        + HelloService.class.getName());
    }

    @Test
    void wsdl404() {
        Assertions.assertThatThrownBy(() -> wsdl404.get().hello("foo"))
                .hasMessageContaining("Could not load http://localhost:8081/services/no-such-service?wsdl"
                        + " to look up the service name for client wsdl404")
                .hasRootCauseInstanceOf(HTTPException.class)
                .hasRootCauseMessage(
                        "HTTP response '404: Not Found' when communicating with http://localhost:8081/services/no-such-service?wsdl");
    }

    @WebService
    public interface HelloService {

        @WebMethod
        String hello(String person);

    }

    @WebService
    public static class HelloServiceImpl implements HelloService {

        @Override
        public String hello(String person) {
            return "Hello " + person;
        }
    }

    /**
     * Sets an endpoint name for the {@code customizedEndpointName} client only.
     */
    @ApplicationScoped
    public static class EndpointNameCustomizer implements ClientFactoryCustomizer {

        @Override
        public void customize(CXFClientInfo cxfClientInfo, JaxWsProxyFactoryBean factory) {
            if ("customizedEndpointName".equals(cxfClientInfo.getConfigKey())) {
                factory.setEndpointName(new QName(NS, "SecondPort"));
            }
        }
    }

}
