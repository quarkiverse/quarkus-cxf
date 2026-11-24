package io.quarkiverse.cxf.deployment.test.otherns;

import jakarta.jws.WebService;

import io.quarkiverse.cxf.deployment.test.ClientWithoutServiceNameTest;

/**
 * An implementation of {@link ClientWithoutServiceNameTest.HelloService} living in a package different from the SEI,
 * so that the service and the port type are in different namespaces.
 */
@WebService
public class HelloServiceOtherNamespaceImpl implements ClientWithoutServiceNameTest.HelloService {

    @Override
    public String hello(String person) {
        return "Hello from other namespace " + person;
    }
}
