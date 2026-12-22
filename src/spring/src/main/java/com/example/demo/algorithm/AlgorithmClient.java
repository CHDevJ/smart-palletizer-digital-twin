package com.example.demo.algorithm;

import com.example.demo.algorithm.AlgorithmDtos.PlanRequest;
import com.example.demo.algorithm.AlgorithmDtos.PlanResponse;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

/** Calls the algorithm server's POST /plan (Spring is its only caller). */
@Slf4j
@Component
public class AlgorithmClient {

    private final RestClient restClient;

    public AlgorithmClient(@Value("${algorithm.base-url:http://localhost:8000}") String baseUrl,
                           @Value("${algorithm.timeout:30s}") Duration timeout) {
        // HTTP/1.1: the default HTTP/2 adds an h2c upgrade header and uvicorn then drops the body (DT-67)
        HttpClient httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    public PlanResponse plan(PlanRequest request) {
        try {
            PlanResponse response = restClient.post()
                    .uri("/plan")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(PlanResponse.class);
            if (response == null || response.plans() == null) {
                throw new AlgorithmException("ALGORITHM_BAD_RESPONSE", "알고리즘 서버 응답이 비어 있습니다.");
            }
            return response;
        } catch (RestClientResponseException e) {
            String code = errorCodeOf(e);
            log.warn("Algorithm server returned {} {} for load job {}", e.getStatusCode().value(), code,
                    request.loadJobId());
            throw new AlgorithmException(code, "알고리즘 서버 오류: " + code, e);
        } catch (ResourceAccessException e) {
            boolean timeout = e.getCause() instanceof HttpTimeoutException;
            String code = timeout ? "ALGORITHM_TIMEOUT" : "ALGORITHM_UNAVAILABLE";
            log.warn("Algorithm server call failed ({}) for load job {}: {}", code, request.loadJobId(),
                    e.getMessage());
            throw new AlgorithmException(code, "알고리즘 서버에 연결할 수 없습니다.", e);
        }
    }

    private static String errorCodeOf(RestClientResponseException e) {
        try {
            ErrorBody body = e.getResponseBodyAs(ErrorBody.class);
            if (body != null && body.error() != null && body.error().code() != null) {
                return body.error().code();
            }
        } catch (RuntimeException ignored) {
            // fall through to the status-based code
        }
        return "ALGORITHM_HTTP_" + e.getStatusCode().value();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorBody(Error error) {
        @JsonIgnoreProperties(ignoreUnknown = true)
        record Error(String code, String message) {
        }
    }
}
