package io.quarkiverse.cxf;

import java.io.StringReader;

import javax.wsdl.Definition;
import javax.wsdl.WSDLException;
import javax.wsdl.factory.WSDLFactory;
import javax.wsdl.xml.WSDLReader;
import javax.xml.namespace.QName;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.xml.sax.InputSource;

public class CxfClientProducerFindServiceNameTest {

    private static final String NS = "http://test.cxf.quarkiverse.io/";
    private static final QName HELLO_PORT_TYPE = new QName(NS, "HelloService");

    @Test
    void severalPortsOfOneServiceCountOnce() throws WSDLException {
        final Definition definition = wsdl("""
                <wsdl:service name="HelloService">
                    <wsdl:port name="HelloSoap11Port" binding="tns:HelloBinding"/>
                    <wsdl:port name="HelloSoap12Port" binding="tns:HelloBinding12"/>
                </wsdl:service>
                """);
        Assertions.assertThat(find(definition, null, null).service()).isEqualTo(new QName(NS, "HelloService"));
        /* Two matching ports: the choice of the endpoint is left to CXF */
        Assertions.assertThat(find(definition, null, null).endpoint()).isNull();
        /* endpoint-name selects one of them */
        Assertions.assertThat(find(definition, null, "HelloSoap12Port").endpoint())
                .isEqualTo(new QName(NS, "HelloSoap12Port"));
    }

    @Test
    void singlePortIsTheEndpoint() throws WSDLException {
        final Definition definition = wsdl("""
                <wsdl:service name="HelloServiceImplService">
                    <wsdl:port name="HelloServiceImplPort" binding="tns:HelloBinding"/>
                    <wsdl:port name="OtherPort" binding="tns:OtherBinding"/>
                </wsdl:service>
                """);
        final CxfClientProducer.ServiceAndEndpoint result = find(definition, null, null);
        Assertions.assertThat(result.service()).isEqualTo(new QName(NS, "HelloServiceImplService"));
        Assertions.assertThat(result.endpoint()).isEqualTo(new QName(NS, "HelloServiceImplPort"));
    }

    @Test
    void portWithUndefinedBindingIgnored() throws WSDLException {
        final Definition definition = wsdl("""
                <wsdl:service name="BrokenService">
                    <wsdl:port name="BrokenPort" binding="tns:NoSuchBinding"/>
                </wsdl:service>
                <wsdl:service name="HelloService">
                    <wsdl:port name="HelloPort" binding="tns:HelloBinding"/>
                </wsdl:service>
                """);
        Assertions.assertThat(find(definition, null, null).service()).isEqualTo(new QName(NS, "HelloService"));
    }

    @Test
    void endpointNameSelectsService() throws WSDLException {
        final Definition definition = ambiguous();
        Assertions.assertThat(find(definition, null, "BetaPort").service()).isEqualTo(new QName(NS, "BetaService"));
        /* The endpoint name is qualified by the namespace of the service even if endpoint-namespace is not set */
        Assertions.assertThat(find(definition, null, "BetaPort").endpoint()).isEqualTo(new QName(NS, "BetaPort"));
        Assertions.assertThat(find(definition, NS, "AlphaPort").service()).isEqualTo(new QName(NS, "AlphaService"));
    }

    @Test
    void endpointNameNotMatching() throws WSDLException {
        final Definition definition = ambiguous();
        Assertions.assertThatThrownBy(() -> find(definition, "http://other/", "AlphaPort"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("contains no port named {http://other/}AlphaPort of type " + HELLO_PORT_TYPE)
                .hasMessageContaining("Ports of that type available in the WSDL: [{" + NS + "}AlphaPort, {" + NS
                        + "}BetaPort]")
                .hasMessageContaining("Make sure that quarkus.cxf.client.myClient.endpoint-name")
                .hasMessageNotContaining("@WebService");
    }

    @Test
    void endpointNameNotMatchingSingleService() throws WSDLException {
        /* The port type matches, only endpoint-name excludes the only port */
        final Definition definition = wsdl("""
                <wsdl:service name="HelloService">
                    <wsdl:port name="HelloPort" binding="tns:HelloBinding"/>
                </wsdl:service>
                """);
        Assertions.assertThatThrownBy(() -> find(definition, null, "Foo"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("contains no port named Foo of type " + HELLO_PORT_TYPE)
                .hasMessageContaining("Ports of that type available in the WSDL: [{" + NS + "}HelloPort]")
                .hasMessageNotContaining("@WebService");
    }

    @Test
    void endpointNameSetButPortTypeNotMatching() throws WSDLException {
        /* With endpoint-name set but no port of the SEI's port type at all, the port type advice still applies */
        final Definition definition = wsdl("""
                <wsdl:service name="OtherService">
                    <wsdl:port name="OtherPort" binding="tns:OtherBinding"/>
                </wsdl:service>
                """);
        Assertions.assertThatThrownBy(() -> find(definition, null, "OtherPort"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("contains no service having a port of type " + HELLO_PORT_TYPE)
                .hasMessageContaining("@WebService annotation on org.acme.HelloService");
    }

    @Test
    void multipleServices() throws WSDLException {
        Assertions.assertThatThrownBy(() -> find(ambiguous(), null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("quarkus.cxf.client.myClient")
                .hasMessageContaining("contains multiple services having a port of type " + HELLO_PORT_TYPE)
                .hasMessageContaining("Set quarkus.cxf.client.myClient.endpoint-name");
    }

    @Test
    void clientNameWithPeriodIsQuoted() throws WSDLException {
        final Definition definition = ambiguous();
        Assertions.assertThatThrownBy(() -> CxfClientProducer.findServiceName(definition, HELLO_PORT_TYPE, null, null,
                "test.wsdl", "my.client", "org.acme.HelloService"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Set quarkus.cxf.client.\"my.client\".endpoint-name");
    }

    @Test
    void noService() throws WSDLException {
        final Definition definition = wsdl("""
                <wsdl:service name="OtherService">
                    <wsdl:port name="OtherPort" binding="tns:OtherBinding"/>
                </wsdl:service>
                """);
        Assertions.assertThatThrownBy(() -> find(definition, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("contains no service having a port of type " + HELLO_PORT_TYPE + ".")
                .hasMessageContaining("Port types available in the WSDL: [{" + NS + "}HelloService, {" + NS
                        + "}OtherService]")
                .hasMessageContaining("@WebService annotation on org.acme.HelloService");
    }

    private static CxfClientProducer.ServiceAndEndpoint find(Definition definition, String endpointNamespace,
            String endpointName) {
        return CxfClientProducer.findServiceName(definition, HELLO_PORT_TYPE, endpointNamespace, endpointName,
                "test.wsdl", "myClient", "org.acme.HelloService");
    }

    private static Definition ambiguous() throws WSDLException {
        return wsdl("""
                <wsdl:service name="AlphaService">
                    <wsdl:port name="AlphaPort" binding="tns:HelloBinding"/>
                </wsdl:service>
                <wsdl:service name="BetaService">
                    <wsdl:port name="BetaPort" binding="tns:HelloBinding"/>
                </wsdl:service>
                """);
    }

    /**
     * @param services the {@code wsdl:service} elements to add to a WSDL document defining port types
     *        {@code HelloService} and {@code OtherService} and bindings {@code HelloBinding}, {@code HelloBinding12}
     *        and {@code OtherBinding}
     * @return the parsed WSDL document
     */
    private static Definition wsdl(String services) throws WSDLException {
        final String xml = """
                <wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
                                  xmlns:tns="%s"
                                  targetNamespace="%s">
                    <wsdl:portType name="HelloService"/>
                    <wsdl:portType name="OtherService"/>
                    <wsdl:binding name="HelloBinding" type="tns:HelloService"/>
                    <wsdl:binding name="HelloBinding12" type="tns:HelloService"/>
                    <wsdl:binding name="OtherBinding" type="tns:OtherService"/>
                    %s
                </wsdl:definitions>
                """.formatted(NS, NS, services);
        final WSDLReader reader = WSDLFactory.newInstance().newWSDLReader();
        reader.setFeature("javax.wsdl.verbose", false);
        return reader.readWSDL(null, new InputSource(new StringReader(xml)));
    }
}
