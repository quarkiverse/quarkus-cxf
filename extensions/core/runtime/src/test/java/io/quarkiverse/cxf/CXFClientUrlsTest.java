package io.quarkiverse.cxf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Tests of the parts of {@link CXFClientUrls} that do not require any configuration.
 * {@link CXFClientUrls#requireEndpointUrl(CxfClientConfig, String, String, String)} is tested in
 * {@code io.quarkiverse.cxf.deployment.test.CXFClientUrlsTest}.
 */
public class CXFClientUrlsTest {

    private static final String HELLO_URL = "https://example.org/hello";
    private static final String HI_URL = "https://example.org/hi";

    @Test
    void getUrls() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of(
                "single", List.of(HELLO_URL),
                "unsorted", List.of(HI_URL, "", HELLO_URL, HI_URL)));

        assertThat(urls.getUrls("single")).containsExactly(HELLO_URL);
        /* Sorted and distinct */
        assertThat(urls.getUrls("unsorted")).containsExactly("", HELLO_URL, HI_URL);
        assertThat(urls.getUrls("unknown")).isEmpty();
    }

    @Test
    void getUrlsWithInjectionPointUrl() {
        final CXFClientUrls urls = new CXFClientUrls(Map.of("client", List.of(HI_URL)));

        /* The URL of the injection point is known already */
        assertThat(urls.getUrls("client", HI_URL)).containsExactly(HI_URL);
        /* The URL of the injection point was not found at build time */
        assertThat(urls.getUrls("client", HELLO_URL)).containsExactly(HELLO_URL, HI_URL);
        assertThat(urls.getUrls("client", "")).containsExactly("", HI_URL);
        assertThat(urls.getUrls("unknown", HELLO_URL)).containsExactly(HELLO_URL);
        assertThat(urls.getUrls("unknown", "")).containsExactly("");
        /* The URLs found at build time are not changed by the lookups above */
        assertThat(urls.getUrls("client")).containsExactly(HI_URL);
        assertThat(urls.getUrls("unknown")).isEmpty();

        assertThatThrownBy(() -> urls.getUrls("client", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("injectionPointUrl");
    }

    @Test
    void immutable() {
        final Map<String, List<String>> source = new HashMap<>();
        source.put("client", new ArrayList<>(List.of(HELLO_URL)));
        final CXFClientUrls urls = new CXFClientUrls(source);

        /* Changes of the source collections are not visible through CXFClientUrls */
        source.get("client").add(HI_URL);
        source.put("other", List.of(HI_URL));
        assertThat(urls.getUrls("client")).containsExactly(HELLO_URL);
        assertThat(urls.getUrls("other")).isEmpty();

        assertUnmodifiable(urls.getUrls("client"));
        assertUnmodifiable(urls.getUrls("unknown"));
        assertUnmodifiable(urls.getUrls("client", HELLO_URL));
        assertUnmodifiable(urls.getUrls("client", HI_URL));
    }

    private static void assertUnmodifiable(Set<String> urls) {
        assertThatThrownBy(() -> urls.add("https://example.org/other"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
