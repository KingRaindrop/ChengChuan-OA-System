package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties =
    "spring.datasource.url=jdbc:h2:mem:error_pages;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
class PilotErrorPageTest {
    @LocalServerPort int port;

    @Test void missingPageAndApiKeepDistinctFormatsThroughContainerErrorDispatch() throws Exception {
        var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        var clientId = UUID.randomUUID().toString();
        for (String path : List.of("/missing-office-page", "/api/v1/missing-office-page")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path + "?private=input"))
                .timeout(Duration.ofSeconds(10)).header("Accept", "text/html")
                .header("X-Request-Id", clientId).GET().build();
            var result = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(404, result.statusCode());
            var id = result.headers().firstValue("X-Request-Id").orElseThrow();
            assertEquals(id, UUID.fromString(id).toString());
            assertNotEquals(clientId, id);
            assertEquals(List.of(id), result.headers().allValues("X-Request-Id"));
            assertEquals(List.of("no-store"), result.headers().allValues("Cache-Control"));
            assertFalse(result.body().contains("missing-office-page"));
            assertFalse(result.body().contains("private=input"));
            String type = result.headers().firstValue("Content-Type").orElseThrow();
            if (path.startsWith("/api/")) {
                assertTrue(type.startsWith("application/json"));
                assertEquals(Map.of("code", "NOT_FOUND", "requestId", id),
                    new ObjectMapper().readValue(result.body(), Map.class));
            } else {
                assertTrue(type.startsWith("text/html"));
                assertTrue(result.body().contains("data-status=\"404\""));
                assertTrue(result.body().contains(id));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"400,INVALID_INPUT", "401,SESSION_EXPIRED", "403,FORBIDDEN", "404,NOT_FOUND",
        "405,METHOD_NOT_ALLOWED", "406,NOT_ACCEPTABLE", "408,REQUEST_TIMEOUT", "409,CONFLICT",
        "413,PAYLOAD_TOO_LARGE", "415,UNSUPPORTED_MEDIA_TYPE", "429,RATE_LIMITED", "500,INTERNAL_ERROR",
        "502,BAD_GATEWAY", "503,UNAVAILABLE", "504,GATEWAY_TIMEOUT", "507,INTERNAL_ERROR"})
    void jsonAndAuditUseTheSameSafeCodeAndId(int status, String code) {
        var recorder = mock(FailureRecorder.class);
        var request = new MockHttpServletRequest("POST", "/error");
        var output = new MockHttpServletResponse();
        String id = UUID.randomUUID().toString();
        request.setAttribute("rid", id);
        request.addHeader("Accept", "application/problem+json");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, status);
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, "private-message");
        var result = new PilotErrorController(recorder).error(request, output);
        assertEquals(status, result.getStatusCode().value());
        assertEquals(MediaType.APPLICATION_JSON, result.getHeaders().getContentType());
        assertEquals(Map.of("code", code, "requestId", id), result.getBody());
        assertEquals(id, output.getHeader("X-Request-Id"));
        verify(recorder).record(request, id, status, code);
    }

    @Test void failedPostNeverReflectsDiagnosticsOrOffersAResubmit() {
        var recorder = mock(FailureRecorder.class);
        var request = new MockHttpServletRequest("POST", "/error");
        var output = new MockHttpServletResponse();
        request.setAttribute("rid", "<script>private-id</script>");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/private-document");
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, new RuntimeException("private-exception"));
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, "private-message");
        var result = new PilotErrorController(recorder).error(request, output);
        assertEquals(500, result.getStatusCode().value());
        String html = assertInstanceOf(String.class, result.getBody());
        String id = output.getHeader("X-Request-Id");
        assertEquals(id, UUID.fromString(id).toString());
        assertTrue(html.contains(id));
        assertTrue(html.contains("href=\"/\""));
        assertFalse(html.contains("<form"));
        assertFalse(html.contains("private-"));
        verify(recorder).record(request, id, 500, "INTERNAL_ERROR");
    }
}
