package io.quarkiverse.cxf;

import static java.util.stream.Collectors.toList;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import javax.wsdl.Binding;
import javax.wsdl.Definition;
import javax.wsdl.Port;
import javax.wsdl.PortType;
import javax.wsdl.Service;
import javax.wsdl.WSDLException;
import javax.xml.namespace.QName;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.inject.Inject;
import jakarta.xml.ws.BindingProvider;

import org.apache.cxf.Bus;
import org.apache.cxf.BusFactory;
import org.apache.cxf.annotations.SchemaValidation.SchemaValidationType;
import org.apache.cxf.configuration.security.AuthorizationPolicy;
import org.apache.cxf.endpoint.Client;
import org.apache.cxf.frontend.ClientProxy;
import org.apache.cxf.jaxws.JaxWsProxyFactoryBean;
import org.apache.cxf.jaxws.support.JaxWsServiceFactoryBean;
import org.apache.cxf.message.Message;
import org.apache.cxf.transport.http.HTTPConduitFactory;
import org.apache.cxf.ws.addressing.WSAContextUtils;
import org.apache.cxf.wsdl.WSDLManager;
import org.jboss.logging.Logger;

import io.quarkiverse.cxf.CxfClientConfig.Auth;
import io.quarkiverse.cxf.annotation.CXFClient;
import io.quarkiverse.cxf.logging.LoggingFactoryCustomizer;
import io.quarkiverse.cxf.vertx.http.client.HttpClientPool;
import io.quarkiverse.cxf.vertx.http.client.VertxHttpClientHTTPConduit;
import io.vertx.core.Vertx;

/**
 * Base producer class for setting up CXF client proxies and {@link CXFClientInfo}s.
 * <p>
 * A class extending this class is generated for each Service Endpoint Interface (SEI) at build time. Those generated
 * classes delegate the client creation to {@link #loadCxfClient(InjectionPoint, CXFClientData)}.
 * <p>
 * Notice the {@link InjectionPoint} parameter of {@link #loadCxfClient(InjectionPoint, CXFClientData)}. It is used to
 * find the configuration for the specific client by key given in <code>@CXFClient("myClient")</code>.
 */
public abstract class CxfClientProducer {

    private static final Logger LOGGER = Logger.getLogger(CxfClientProducer.class);

    public static final String RUNTIME_INITIALIZED_PROXY_MARKER_INTERFACE_PACKAGE = "io.quarkiverse.cxf.runtime.proxy";
    public static final String RUNTIME_INITIALIZED_PROXY_MARKER_INTERFACE_NAME = "io.quarkiverse.cxf.runtime.proxy.RuntimeInitializedProxyMarker";

    @Inject
    CxfConfig config;

    @Inject
    CxfFixedConfig fixedConfig;

    @Inject
    @Any
    Instance<ClientFactoryCustomizer> customizers;

    @Inject
    HttpClientPool httpClientPool;

    @Inject
    Vertx vertx;

    @Inject
    CXFClientUrls clientUrls;

    private LoggingFactoryCustomizer loggingFactoryCustomizer;

    @PostConstruct
    void init() {
        this.loggingFactoryCustomizer = new LoggingFactoryCustomizer(config);
    }

    /**
     * Must be public, otherwise: java.lang.VerifyError: Bad access to protected data in invokevirtual
     */
    public Object loadCxfClient(InjectionPoint ip, CXFClientData meta) {
        return produceCxfClient(selectorCXFClientInfo(config, fixedConfig, clientUrls, ip, meta, vertx));
    }

    /**
     * Called from the <code>{SEI}CxfClientProducer.closeClient(@Disposes @CXFClient {SEI} client)</code> generated in
     * {@code io.quarkiverse.cxf.deployment.CxfClientProcessor.generateCxfClientProducer()}.
     *
     * @param client the CXF client to close
     */
    public void closeCxfClient(Object client) {
        try {
            ((Closeable) client).close();
        } catch (IOException e) {
            throw new RuntimeException("Could not close CXF client " + client.getClass().getName(), e);
        }
    }

    /**
     * Must be public, otherwise: java.lang.VerifyError: Bad access to protected data in invokevirtual
     */
    public CXFClientInfo loadCxfClientInfo(InjectionPoint ip, CXFClientData meta) {
        return selectorCXFClientInfo(config, fixedConfig, clientUrls, ip, meta, vertx);
    }

    /**
     * The main workhorse producing a CXF client proxy.
     *
     * @param cxfClientInfo
     * @return
     */
    private Object produceCxfClient(CXFClientInfo cxfClientInfo) {
        final String sei = cxfClientInfo.getSei();
        Class<?> seiClass;
        try {
            seiClass = Class.forName(sei, false, Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException e) {
            LOGGER.errorf("WebService interface (client) class %s not found", sei);
            return null;
        }
        Class<?>[] interfaces;
        try {
            interfaces = cxfClientInfo.isProxyClassRuntimeInitialized()
                    ? new Class<?>[] {
                            BindingProvider.class,
                            Closeable.class,
                            Client.class,
                            Class.forName(RUNTIME_INITIALIZED_PROXY_MARKER_INTERFACE_NAME, true,
                                    Thread.currentThread().getContextClassLoader())
                    }
                    : new Class<?>[] {
                            BindingProvider.class,
                            Closeable.class,
                            Client.class
                    };
        } catch (ClassNotFoundException e) {
            throw new RuntimeException("Could not load " + RUNTIME_INITIALIZED_PROXY_MARKER_INTERFACE_NAME, e);
        }
        final QuarkusClientFactoryBean quarkusClientFactoryBean = new QuarkusClientFactoryBean(seiClass);
        final QuarkusJaxWsProxyFactoryBean factory = new QuarkusJaxWsProxyFactoryBean(
                quarkusClientFactoryBean,
                vertx,
                cxfClientInfo.getWorkerDispatchTimeout(),
                interfaces);
        final Map<String, Object> props = new LinkedHashMap<>();
        factory.setProperties(props);
        props.put(CXFClientInfo.class.getName(), cxfClientInfo);
        final String wsdlUrl = cxfClientInfo.getWsdlUrl();
        /*
         * If the SEI does not specify any service name, the service name is chosen by the server and we cannot derive
         * it reliably from the SEI. If there is a WSDL, we look the service up there later.
         * See https://github.com/quarkiverse/quarkus-cxf/issues/1925
         */
        final boolean lookUpServiceNameInWsdl = wsdlUrl != null && !wsdlUrl.isEmpty()
                && (cxfClientInfo.getWsName() == null || cxfClientInfo.getWsName().isEmpty());
        if (!lookUpServiceNameInWsdl) {
            LOGGER.debugf("using servicename {%s}%s", cxfClientInfo.getWsNamespace(), cxfClientInfo.getWsName());
            factory.setServiceName(new QName(cxfClientInfo.getWsNamespace(), cxfClientInfo.getWsName()));
        }
        final QName configuredEndpointName = cxfClientInfo.getEpName() != null
                ? new QName(cxfClientInfo.getEpNamespace(), cxfClientInfo.getEpName())
                : null;
        if (configuredEndpointName != null) {
            factory.setEndpointName(configuredEndpointName);
        }
        factory.setAddress(cxfClientInfo.getEndpointAddress());
        if (cxfClientInfo.getSoapBinding() != null) {
            factory.setBindingId(cxfClientInfo.getSoapBinding());
        }
        if (wsdlUrl != null && !wsdlUrl.isEmpty()) {
            factory.setWsdlURL(wsdlUrl);
        }

        final AuthorizationPolicy authorizationPolicy = authorizationPolicy(cxfClientInfo.getAuth());
        if (authorizationPolicy != null && !cxfClientInfo.isSecureWsdlAccess()) {
            props.put(AuthorizationPolicy.class.getName(), authorizationPolicy);
        }

        final String clientString = "client " + cxfClientInfo.getConfigKey();
        CXFRuntimeUtils.addBeans(cxfClientInfo.getFeatures(), "feature", clientString, sei, factory.getFeatures());
        CXFRuntimeUtils.addBeans(cxfClientInfo.getHandlers(), "handler", clientString, sei, factory.getHandlers());
        CXFRuntimeUtils.addBeans(cxfClientInfo.getInInterceptors(), "inInterceptor", clientString, sei,
                factory.getInInterceptors());
        CXFRuntimeUtils.addBeans(cxfClientInfo.getOutInterceptors(), "outInterceptor", clientString, sei,
                factory.getOutInterceptors());
        CXFRuntimeUtils.addBeans(cxfClientInfo.getOutFaultInterceptors(), "outFaultInterceptor", clientString, sei,
                factory.getOutFaultInterceptors());
        CXFRuntimeUtils.addBeans(cxfClientInfo.getInFaultInterceptors(), "inFaultInterceptor", clientString, sei,
                factory.getInFaultInterceptors());

        {
            final String value = cxfClientInfo.getDecoupledEndpointBase();
            if (value != null) {
                props.put(WSAContextUtils.DECOUPLED_ENDPOINT_BASE_PROPERTY, value);
            }
        }
        if (cxfClientInfo.isRedirectRelativeUri()) {
            props.put(VertxHttpClientHTTPConduit.AUTO_REDIRECT_ALLOW_REL_URI, Boolean.TRUE);
        }
        {
            final int value = cxfClientInfo.getMaxSameUri();
            if (value > 0) {
                /* 0 is the deafult that makes no difference in the handling so we can ignore it here */
                props.put(VertxHttpClientHTTPConduit.AUTO_REDIRECT_MAX_SAME_URI_COUNT, value);
            }
        }

        loggingFactoryCustomizer.customize(cxfClientInfo, factory);
        customizers.forEach(customizer -> customizer.customize(cxfClientInfo, factory));

        final Bus bus = BusFactory.getDefaultBus();
        final QuarkusHTTPConduitFactory conduitFactory = new QuarkusHTTPConduitFactory(
                fixedConfig,
                cxfClientInfo,
                authorizationPolicy,
                vertx,
                httpClientPool);
        props.put(HTTPConduitFactory.class.getName(), conduitFactory);
        Object result;
        final HTTPConduitFactory origConduitFactory = bus.getExtension(HTTPConduitFactory.class);
        try {
            /*
             * Workaround for https://github.com/quarkiverse/quarkus-cxf/issues/1264
             * We set the client specific HTTPConduitFactory on the bus temporarily,
             * so that it is honored for getting the WSDL.
             * We assume that no other tread is accessing the HTTPConduitFactory.class extension in parallel
             */
            bus.setExtension(conduitFactory, HTTPConduitFactory.class);

            /*
             * Must be done after setting the client specific HTTPConduitFactory so that it is honored for getting
             * the WSDL. getServiceQName(false) does not set the default service name as a side effect.
             * We do not override the service name possibly set by a ClientFactoryCustomizer
             */
            if (lookUpServiceNameInWsdl && factory.getServiceFactory().getServiceQName(false) == null) {
                final ServiceAndEndpoint found = lookUpServiceName(bus, wsdlUrl, quarkusClientFactoryBean,
                        cxfClientInfo, clientString, sei);
                factory.setServiceName(found.service());
                /*
                 * Pass the port found in the WSDL as the endpoint name, so that CXF does not have to guess it.
                 * See https://github.com/quarkiverse/quarkus-cxf/issues/2494
                 * If endpoint-name is set, the found port always has the configured name, but it is qualified by the
                 * namespace of the service found in the WSDL.
                 * We do not override an endpoint name possibly set by a ClientFactoryCustomizer.
                 * getEndpointName() has no side effects.
                 */
                if (found.endpoint() != null
                        && Objects.equals(factory.getEndpointName(), configuredEndpointName)) {
                    LOGGER.debugf("using endpoint name %s found in %s", found.endpoint(), wsdlUrl);
                    factory.setEndpointName(found.endpoint());
                }
            }

            LOGGER.debug("cxf client loaded for " + sei);
            result = factory.create();
        } finally {
            bus.setExtension(origConduitFactory, HTTPConduitFactory.class);
        }

        final Client client = ClientProxy.getClient(result);
        {
            final SchemaValidationType value = cxfClientInfo.getSchemaValidationEnabledFor();
            if (value != null) {
                client.getEndpoint().getEndpointInfo().setProperty(Message.SCHEMA_VALIDATION_TYPE, value);
            }
        }

        return result;
    }

    /**
     * The result of a WSDL service lookup.
     *
     * @param service the name of the found service
     * @param endpoint the name of the only port of {@link #service} matching the lookup criteria, qualified by the
     *        namespace of the service; {@code null} if several ports match, e.g. a SOAP 1.1 and a SOAP 1.2 one
     */
    record ServiceAndEndpoint(QName service, QName endpoint) {
    }

    /**
     * Look up the WSDL service having a port bound to the port type of the given SEI.
     *
     * @return the service to use and possibly the endpoint
     * @throws RuntimeException if the WSDL cannot be loaded
     * @throws IllegalStateException if the WSDL contains no such service or multiple such services
     */
    private static ServiceAndEndpoint lookUpServiceName(
            Bus bus,
            String wsdlUrl,
            QuarkusClientFactoryBean clientFactoryBean,
            CXFClientInfo cxfClientInfo,
            String clientString,
            String sei) {
        final Definition definition;
        try {
            /* WSDLManager caches the definition, so that CXF does not need to download it again */
            definition = bus.getExtension(WSDLManager.class).getDefinition(wsdlUrl);
        } catch (WSDLException | RuntimeException e) {
            /* QuarkusWSDLManager reports some failures, such as HTTP 404, as plain RuntimeExceptions */
            throw new RuntimeException("Could not load %s to look up the service name for %s".formatted(wsdlUrl,
                    clientString), e);
        }
        final QName portTypeName = ((JaxWsServiceFactoryBean) clientFactoryBean.getServiceFactory())
                .getJaxWsImplementorInfo()
                .getInterfaceName();
        final ServiceAndEndpoint result = findServiceName(
                definition,
                portTypeName,
                cxfClientInfo.getEpNamespace(),
                cxfClientInfo.getEpName(),
                wsdlUrl,
                cxfClientInfo.getConfigKey(),
                sei);
        LOGGER.debugf("using servicename %s found in %s by port type %s", result.service(), wsdlUrl, portTypeName);
        return result;
    }

    /**
     * Find the only service in the given WSDL {@code definition} having a port bound to the given {@code portTypeName}.
     * Several ports of the same service (e.g. a SOAP 1.1 and a SOAP 1.2 one) count as one service.
     *
     * @param definition the WSDL document to search
     * @param portTypeName the name of the port type corresponding to the client's SEI
     * @param endpointNamespace the value of {@code quarkus.cxf.client."client-name".endpoint-namespace} or {@code null}
     * @param endpointName the value of {@code quarkus.cxf.client."client-name".endpoint-name} or {@code null}; if set,
     *        only ports having this name are considered
     * @param wsdlUrl the location of the {@code definition}, used in exception messages
     * @param configKey the client name or {@code null}, used in exception messages
     * @param sei the class name of the client's SEI, used in exception messages
     * @return the found service and, if exactly one of its ports matches, also that port as the endpoint name
     * @throws IllegalStateException if there is no such service or if there are multiple ones
     */
    static ServiceAndEndpoint findServiceName(
            Definition definition,
            QName portTypeName,
            String endpointNamespace,
            String endpointName,
            String wsdlUrl,
            String configKey,
            String sei) {
        final String portFilter = endpointName == null
                ? ""
                : " named " + (endpointNamespace == null || endpointNamespace.isEmpty()
                        ? endpointName
                        : new QName(endpointNamespace, endpointName).toString());
        ServiceAndEndpoint result = null;
        for (Object s : definition.getAllServices().values()) {
            final Service service = (Service) s;
            final QName serviceName = service.getQName();
            for (Object p : service.getPorts().values()) {
                final Port port = (Port) p;
                if (!matches(service, port, portTypeName, endpointNamespace, endpointName)) {
                    continue;
                }
                if (result == null) {
                    result = new ServiceAndEndpoint(serviceName,
                            new QName(serviceName.getNamespaceURI(), port.getName()));
                } else if (!result.service().equals(serviceName)) {
                    final String clientKey = clientKey(configKey);
                    throw new IllegalStateException("Cannot determine the WSDL service for " + clientKey
                            + " because the WSDL " + wsdlUrl + " contains multiple services having a port of type "
                            + portTypeName + portFilter + ", such as " + result.service() + " and " + serviceName
                            + ". Set " + clientKey + ".endpoint-name (and " + clientKey
                            + ".endpoint-namespace if needed) to the name of the port you want to use.");
                } else {
                    /* Several matching ports of one service, e.g. SOAP 1.1 and SOAP 1.2: leave the choice to CXF */
                    result = new ServiceAndEndpoint(serviceName, null);
                }
            }
        }
        if (result == null) {
            final String clientKey = clientKey(configKey);
            final List<String> portsOfPortType = endpointName == null
                    ? List.of()
                    : portsBoundTo(definition, portTypeName);
            if (!portsOfPortType.isEmpty()) {
                /* The port type matches, only the endpoint-name filter excluded all ports */
                throw new IllegalStateException("Cannot determine the WSDL service for " + clientKey
                        + " because the WSDL " + wsdlUrl + " contains no port" + portFilter + " of type " + portTypeName
                        + ". Ports of that type available in the WSDL: " + portsOfPortType + ". Make sure that "
                        + clientKey + ".endpoint-name (and " + clientKey + ".endpoint-namespace if set) match one of them.");
            }
            throw new IllegalStateException("Cannot determine the WSDL service for " + clientKey
                    + " because the WSDL " + wsdlUrl + " contains no service having a port of type " + portTypeName
                    + portFilter + ". Port types available in the WSDL: "
                    + definition.getAllPortTypes().keySet().stream().map(Object::toString).sorted().toList()
                    + ". Make sure that the name and targetNamespace attributes of the @WebService annotation on "
                    + sei + " match one of them.");
        }
        return result;
    }

    /*
     * Computed only on the failure paths of findServiceName()
     */
    private static String clientKey(String configKey) {
        return "quarkus.cxf.client."
                + (configKey != null ? QuarkusCxfUtils.quoteCongurationKeyIfNeeded(configKey) : "\"client-name\"");
    }

    /**
     * @return the sorted names of all ports bound to the given {@code portTypeName}, qualified by the namespace of their
     *         service; used only for exception messages
     */
    private static List<String> portsBoundTo(Definition definition, QName portTypeName) {
        final List<String> result = new ArrayList<>();
        for (Object s : definition.getAllServices().values()) {
            final Service service = (Service) s;
            for (Object p : service.getPorts().values()) {
                final Port port = (Port) p;
                if (matches(service, port, portTypeName, null, null)) {
                    result.add(new QName(service.getQName().getNamespaceURI(), port.getName()).toString());
                }
            }
        }
        result.sort(null);
        return result;
    }

    /**
     * @return {@code true} if the given {@code port} of the given {@code service} is bound to {@code portTypeName}
     *         and, if {@code endpointName} is set, has that name
     */
    private static boolean matches(Service service, Port port, QName portTypeName, String endpointNamespace,
            String endpointName) {
        if (endpointName != null
                && (!endpointName.equals(port.getName())
                        || (endpointNamespace != null && !endpointNamespace.isEmpty()
                                && !endpointNamespace.equals(service.getQName().getNamespaceURI())))) {
            return false;
        }
        final Binding binding = port.getBinding();
        final PortType portType = binding != null ? binding.getPortType() : null;
        return portType != null && portTypeName.equals(portType.getQName());
    }

    private static AuthorizationPolicy authorizationPolicy(Auth authorization) {
        final String username = authorization.username().orElse(null);
        final String type = authorization.scheme().orElse(null);
        final String header = authorization.token().orElse(null);
        if (username != null || type != null || header != null) {
            final String password = authorization.password().orElse(null);
            final AuthorizationPolicy authPolicy = new AuthorizationPolicy();
            authPolicy.setUserName(username);
            if (password != null) {
                authPolicy.setPassword(password);
            }
            authPolicy.setAuthorizationType(type);
            authPolicy.setAuthorization(header);
            return authPolicy;
        }
        return null;
    }

    /**
     * Selects the configuration for the client injected at the given {@link InjectionPoint} using
     * {@link #selectClientConfig(CxfConfig, CxfFixedConfig, CXFClientUrls, String, String, String)} and creates a
     * {@link CXFClientInfo} out of it.
     *
     * @param config the runtime configuration
     * @param fixedConfig the build time configuration
     * @param clientUrls the values of {@link CXFClient#url()} of all injection points found at build time
     * @param ip the injection point of the client or of its {@link CXFClientInfo}
     * @param meta the build time metadata of the client's Service Endpoint Interface
     * @param vertx the {@link Vertx} instance to pass to the new {@link CXFClientInfo}
     * @return a new {@link CXFClientInfo}
     * @throws IllegalStateException if no configuration can be selected for the given {@link InjectionPoint},
     *         or if the selected configuration is not valid,
     *         or if the URL of the remote service endpoint cannot be figured out using
     *         {@link CXFClientUrls#requireEndpointUrl(CxfClientConfig, String, String, String)}
     * @since 4.1.0
     */
    protected static CXFClientInfo selectorCXFClientInfo(
            CxfConfig config,
            CxfFixedConfig fixedConfig,
            CXFClientUrls clientUrls,
            InjectionPoint ip,
            CXFClientData meta,
            Vertx vertx) {

        final CXFClient anno = ip.getAnnotated().getAnnotation(CXFClient.class);
        final String configKey = anno != null ? anno.value() : "";
        final String url = anno != null ? anno.url() : "";
        /*
         * No configuration can be selected only for clients injected without a client name:
         * for the named ones, CxfConfig.clients() returns a configuration consisting of default values,
         * if there are no options set for the given client name.
         */
        final ClientConfigSelection selection = selectClientConfig(
                config, fixedConfig, clientUrls, meta.getSei(), configKey, url)
                .orElseThrow(() -> new IllegalStateException(
                        "Cannot create a client for the service interface " + meta.getSei() + " injected into "
                                + ip.getMember() + " without a client name,"
                                + " because there is no quarkus.cxf.client.\"client-name\".service-interface = "
                                + meta.getSei() + " in the configuration; either set"
                                + " quarkus.cxf.client.\"client-name\".service-interface = " + meta.getSei()
                                + " for exactly one client or inject the client using an explicit client name,"
                                + " e.g. @" + CXFClient.class.getSimpleName() + "(\"client-name\");"
                                + " in both cases, quarkus.cxf.client.\"client-name\".client-endpoint-url"
                                + " has to be set for that client;"
                                + " alternatively, specify the URL of the remote service endpoint through"
                                + " the url attribute of @" + CXFClient.class.getSimpleName()
                                + " on all injection points of that client"));
        return new CXFClientInfo(
                meta,
                config,
                selection.config(),
                selection.configKey(),
                clientUrls.requireEndpointUrl(selection.config(), selection.configKey(), meta.getSei(), url),
                vertx);
    }

    /**
     * Selects the configuration for the given client without validating it.
     * <p>
     * If the given {@code configKey} is neither {@code null} nor empty, then the configuration available under
     * {@code quarkus.cxf.client."configKey"} is selected.
     * That configuration consists of default values, if no runtime option is set for the given {@code configKey}.
     * Otherwise, the only {@code quarkus.cxf.client."client-name"} having {@code service-interface} equal to the given
     * {@code sei} is selected.
     *
     * @param config the runtime configuration
     * @param fixedConfig the build time configuration
     * @param sei the fully qualified class name of the client's Service Endpoint Interface
     * @param configKey the client name, such as {@code client-name} in
     *        {@code quarkus.cxf.client."client-name".client-endpoint-url}; {@code null} or empty if the client was
     *        injected without a name
     * @return the selected configuration or an empty {@link Optional} if there is no configuration for the given
     *         client
     * @throws IllegalStateException if the given {@code configKey} is {@code null} or empty and there are multiple
     *         clients having {@code service-interface} equal to the given {@code sei}
     * @since 4.0.0
     */
    public static Optional<ClientConfigSelection> selectClientConfig(
            CxfConfig config,
            CxfFixedConfig fixedConfig,
            String sei,
            String configKey) {

        if (configKey != null && !configKey.isEmpty()) {
            /*
             * CxfConfig.clients() does not contain the keys of the clients having only build time options, such as
             * service-interface, set. But as it is annotated with @WithDefaults, it returns a configuration with
             * default values for those.
             */
            return Optional.ofNullable(config.getClient(configKey))
                    .map(clientConfig -> new ClientConfigSelection(configKey, clientConfig));
        }

        /* No client name was specified, thus we look for the configuration by the SEI */
        final List<String> keylist = fixedConfig.clients()
                .entrySet()
                .stream()
                .filter(kv -> kv.getValue() != null)
                .filter(kv -> kv.getValue().serviceInterface().isPresent())
                .filter(kv -> kv.getValue().serviceInterface().get().equals(sei))
                .map(Map.Entry::getKey)
                .collect(toList());

        switch (keylist.size()) {
            case 0:
                return Optional.empty();
            case 1:
                return Optional.of(new ClientConfigSelection(keylist.get(0), config.clients().get(keylist.get(0))));
            default:
                throw new IllegalStateException("quarkus.cxf.client.\"client-name\".service-interface = " + sei
                        + " expected once, but found " + keylist.size() + " times in "
                        + keylist.stream()
                                .map(k -> "quarkus.cxf.client." + QuarkusCxfUtils.quoteCongurationKeyIfNeeded(k)
                                        + ".service-interface")
                                .collect(Collectors.joining(", "))
                        + "; either inject the client using an explicit client name, e.g. @CXFClient(\"client-name\"),"
                        + " or keep that service-interface only in one of those configurations");
        }
    }

    /**
     * Selects the configuration for the given client without validating it.
     * <p>
     * The configuration is selected in the same way as in
     * {@link #selectClientConfig(CxfConfig, CxfFixedConfig, String, String)}.
     * In addition to that, if the client was injected without a client name,
     * and if there is no {@code quarkus.cxf.client."client-name"} having {@code service-interface} equal to the given
     * {@code sei},
     * and if any injection point of such a client specifies a non-empty {@link CXFClient#url()},
     * then the given {@code sei} is used as the client name
     * and the configuration available under {@code quarkus.cxf.client."sei"} is selected.
     * That configuration consists of default values, if no runtime option is set for that client name.
     *
     * @param config the runtime configuration
     * @param fixedConfig the build time configuration
     * @param clientUrls the values of {@link CXFClient#url()} of all injection points found at build time
     * @param sei the fully qualified class name of the client's Service Endpoint Interface
     * @param configKey the client name, such as {@code client-name} in
     *        {@code quarkus.cxf.client."client-name".client-endpoint-url}; {@code null} or empty if the client was
     *        injected without a name
     * @param url the raw value of {@link CXFClient#url()} of the injection point that is currently being satisfied;
     *        an empty string if there is no such injection point or if it does not specify {@link CXFClient#url()}
     * @return the selected configuration or an empty {@link Optional} if there is no configuration for the given
     *         client
     * @throws IllegalStateException if the given {@code configKey} is {@code null} or empty and there are multiple
     *         clients having {@code service-interface} equal to the given {@code sei}
     * @since 4.1.0
     */
    public static Optional<ClientConfigSelection> selectClientConfig(
            CxfConfig config,
            CxfFixedConfig fixedConfig,
            CXFClientUrls clientUrls,
            String sei,
            String configKey,
            String url) {
        final Optional<ClientConfigSelection> selection = selectClientConfig(config, fixedConfig, sei, configKey);
        if (selection.isPresent() || (configKey != null && !configKey.isEmpty())) {
            return selection;
        }
        return clientUrls.getUrls(sei, url).stream().anyMatch(u -> !u.isEmpty())
                ? Optional.of(new ClientConfigSelection(sei, config.getClient(sei)))
                : Optional.empty();
    }

    /**
     * A client name together with the configuration available under that name.
     *
     * @param configKey the client name, such as {@code client-name} in
     *        {@code quarkus.cxf.client."client-name".client-endpoint-url}; never {@code null} or empty
     * @param config the configuration available under {@code quarkus.cxf.client."configKey"}; never {@code null}
     * @since 4.0.0
     */
    public record ClientConfigSelection(String configKey, CxfClientConfig config) {
        /**
         * @throws NullPointerException if {@code config} is {@code null}
         * @throws IllegalArgumentException if {@code configKey} is {@code null} or empty
         * @since 4.1.0
         */
        public ClientConfigSelection {
            Objects.requireNonNull(config, "config");
            if (configKey == null || configKey.isEmpty()) {
                throw new IllegalArgumentException("configKey must be neither null nor empty");
            }
        }
    }

    public interface ClientFactoryCustomizer {
        void customize(CXFClientInfo cxfClientInfo, JaxWsProxyFactoryBean factory);
    }
}
