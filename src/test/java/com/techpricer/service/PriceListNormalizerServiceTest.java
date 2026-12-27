package com.techpricer.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpricer.model.Product;
import com.techpricer.service.PriceListNormalizerService.NormalizationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PriceListNormalizerServiceTest {

    private static final String API_URL = "https://api.openai.com/v1/chat/completions";
    private static final String MODEL = "gpt-4.1-mini";
    private static final String API_KEY = "sk-test-key";

    private ObjectMapper objectMapper;
    private RestTemplate restTemplate;
    private MockRestServiceServer mockServer;
    private PriceListNormalizerService service;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        restTemplate = new RestTemplate();
        mockServer = MockRestServiceServer.createServer(restTemplate);
        service = new PriceListNormalizerService(objectMapper, restTemplate, API_URL, MODEL, API_KEY);
    }

    @Test
    void normalize_ShouldReturnEmptyListWhenBlank() {
        assertTrue(service.normalize(null).isEmpty());
        assertTrue(service.normalize("").isEmpty());
        assertTrue(service.normalize("   \n\t  ").isEmpty());
        mockServer.verify();
    }

    @Test
    void normalize_ShouldThrowWhenApiKeyNotConfigured() {
        PriceListNormalizerService unconfigured = new PriceListNormalizerService(
                objectMapper, restTemplate, API_URL, MODEL, "   ");

        assertFalse(unconfigured.isConfigured());
        NormalizationException ex = assertThrows(
                NormalizationException.class,
                () -> unconfigured.normalize("▪️IPHONE 15 - *$690*"));
        assertTrue(ex.getMessage().contains("GROQ_API_KEY"));
        mockServer.verify();
    }

    @Test
    void normalize_ShouldSendStrictOpenAiSchemaAndExpandVariants() throws Exception {
        String rawWrapper = objectMapper.writeValueAsString(
                Map.of("data", "► *IPHONE*\n▪️IPHONE 15 128GB - *$690*\nBLACK / BLUE"));

        String modelJsonPayload = """
                {
                  "groups": [
                    {
                      "c": " IPHONE ",
                      "items": [
                        {"n": " IPHONE 15 128GB ", "p": 690, "v": [" BLACK ", "BLUE", "  "], "note": null},
                        {"n": "IPHONE 16 128GB", "p": 800, "v": null, "note": "ULTIMO"},
                        {"n": "INVALIDO", "p": -10, "v": null, "note": null}
                      ]
                    },
                    {
                      "c": "MOTOROLA",
                      "items": [
                        {"n": "MOTOROLA G17 8/256GB", "p": 225.5, "v": ["BLUE", "PURPLE"], "note": "S/CARG"},
                        {"n": "MOTOROLA G17 4/128GB", "p": 175, "v": ["ARANDANO"], "note": "(LOC)"}
                      ]
                    }
                  ]
                }
                """;
        String openAiResponse = objectMapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of(
                        "finish_reason", "stop",
                        "message", Map.of("role", "assistant", "content", modelJsonPayload)))));

        mockServer.expect(requestTo(API_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + API_KEY))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(request -> {
                    JsonNode body = objectMapper.readTree(request.getBody().toString());
                    assertEquals(MODEL, body.path("model").asText());
                    assertEquals(0, body.path("temperature").asInt());
                    assertFalse(body.has("reasoning_effort"));

                    JsonNode responseFormat = body.path("response_format");
                    assertEquals("json_schema", responseFormat.path("type").asText());
                    assertTrue(responseFormat.path("json_schema").path("strict").asBoolean());

                    JsonNode rootSchema = responseFormat.path("json_schema").path("schema");
                    assertFalse(rootSchema.path("additionalProperties").asBoolean());
                    JsonNode groupSchema = rootSchema.path("properties").path("groups").path("items");
                    assertFalse(groupSchema.path("additionalProperties").asBoolean());
                    JsonNode itemSchema = groupSchema.path("properties").path("items").path("items");
                    assertFalse(itemSchema.path("additionalProperties").asBoolean());

                    assertEquals(
                            "► *IPHONE*\n▪️IPHONE 15 128GB - *$690*\nBLACK / BLUE",
                            body.path("messages").path(1).path("content").asText());
                })
                .andRespond(withSuccess(openAiResponse, MediaType.APPLICATION_JSON));

        List<Product> products = service.normalize(rawWrapper);

        mockServer.verify();
        assertEquals(6, products.size());

        assertEquals("IPHONE 15 128GB BLACK", products.get(0).getName());
        assertEquals(690.0, products.get(0).getOriginalPriceUsd());
        assertEquals("IPHONE", products.get(0).getCategory());

        assertEquals("IPHONE 15 128GB BLUE", products.get(1).getName());
        assertEquals(690.0, products.get(1).getOriginalPriceUsd());
        assertEquals("IPHONE", products.get(1).getCategory());

        assertEquals("IPHONE 16 128GB (ULTIMO)", products.get(2).getName());
        assertEquals(800.0, products.get(2).getOriginalPriceUsd());
        assertEquals("IPHONE", products.get(2).getCategory());

        assertEquals("MOTOROLA G17 8/256GB BLUE (S/CARG)", products.get(3).getName());
        assertEquals(225.5, products.get(3).getOriginalPriceUsd());
        assertEquals("MOTOROLA", products.get(3).getCategory());

        assertEquals("MOTOROLA G17 8/256GB PURPLE (S/CARG)", products.get(4).getName());
        assertEquals(225.5, products.get(4).getOriginalPriceUsd());
        assertEquals("MOTOROLA", products.get(4).getCategory());

        assertEquals("MOTOROLA G17 4/128GB ARANDANO (LOC)", products.get(5).getName());
        assertEquals(175.0, products.get(5).getOriginalPriceUsd());
        assertEquals("MOTOROLA", products.get(5).getCategory());
    }

    @Test
    void normalize_ShouldThrowWhenTruncatedByLength() throws Exception {
        String openAiResponse = objectMapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of(
                        "finish_reason", "length",
                        "message", Map.of("role", "assistant", "content", "{\"groups\":[")))));

        mockServer.expect(requestTo(API_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(openAiResponse, MediaType.APPLICATION_JSON));

        NormalizationException ex = assertThrows(
                NormalizationException.class,
                () -> service.normalize("▪️IPHONE 15 - $690"));
        assertTrue(ex.getMessage().contains("length"));
        mockServer.verify();
    }

    @Test
    void normalize_ShouldThrowWhenModelRefuses() throws Exception {
        String openAiResponse = objectMapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of(
                        "finish_reason", "stop",
                        "message", Map.of("role", "assistant", "refusal", "No puedo procesar esto.")))));

        mockServer.expect(requestTo(API_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(openAiResponse, MediaType.APPLICATION_JSON));

        NormalizationException ex = assertThrows(
                NormalizationException.class,
                () -> service.normalize("▪️IPHONE 15 - $690"));
        assertTrue(ex.getMessage().contains("rechazó"));
        mockServer.verify();
    }

    @Test
    void normalize_ShouldThrowWhenApiReturnsHttpError() {
        mockServer.expect(requestTo(API_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        assertThrows(
                NormalizationException.class,
                () -> service.normalize("▪️IPHONE 15 - $690"));
        mockServer.verify();
    }

    @Test
    void splitIntoChunks_ShouldKeepSmallListAsSingleChunk() {
        String small = "► IPHONE\n▪️IPHONE 15 - $690\nBLACK / BLUE";
        List<String> chunks = PriceListNormalizerService.splitIntoChunks(small, 4, 60);
        assertEquals(1, chunks.size());
        assertEquals(small, chunks.get(0));
    }

    @Test
    void splitIntoChunks_ShouldBalanceByCategoryHeadersAndPreserveOrder() {
        String input = """
                ► IPHONE
                ▪️IPHONE 15 - $690
                BLACK
                ▪️IPHONE 16 - $800
                BLUE

                ► SAMSUNG
                ▪️SAMSUNG S25 - $690
                SILVER
                ▪️SAMSUNG S26 - $750
                BLACK

                ► MOTOROLA
                ▪️MOTOROLA G06 - $145
                BLUE
                ▪️MOTOROLA G17 - $175
                PINK
                """;

        List<String> chunks = PriceListNormalizerService.splitIntoChunks(input, 3, 6);

        assertEquals(3, chunks.size());
        assertTrue(chunks.get(0).startsWith("► IPHONE"));
        assertTrue(chunks.get(1).startsWith("► SAMSUNG"));
        assertTrue(chunks.get(2).startsWith("► MOTOROLA"));

        String combined = String.join("\n\n", chunks);
        assertTrue(combined.indexOf("IPHONE 15") < combined.indexOf("SAMSUNG S25"));
        assertTrue(combined.indexOf("SAMSUNG S25") < combined.indexOf("MOTOROLA G06"));
    }

    @Test
    void splitIntoChunks_ShouldSubdivideHugeSingleCategoryPreservingHeader() {
        StringBuilder sb = new StringBuilder("► XIAOMI\n");
        for (int i = 1; i <= 15; i++) {
            sb.append("\n▪️XIAOMI MODELO ").append(i).append(" - $").append(100 + i).append("\nBLACK\n");
        }

        List<String> chunks = PriceListNormalizerService.splitIntoChunks(sb.toString(), 3, 10);

        assertTrue(chunks.size() >= 2 && chunks.size() <= 3,
                "Expected 2 or 3 chunks, got " + chunks.size());
        for (String chunk : chunks) {
            assertTrue(chunk.startsWith("► XIAOMI"),
                    "Every chunk should keep the category header, got:\n" + chunk);
        }
        String combined = String.join("\n", chunks);
        assertTrue(combined.contains("XIAOMI MODELO 1 "));
        assertTrue(combined.contains("XIAOMI MODELO 15 "));
    }

    @Test
    void normalize_ShouldProcessChunksInParallelAndPreserveOrder() throws Exception {
        String input = """
                ► IPHONE
                ▪️IPHONE 15 - $690
                BLACK

                ► SAMSUNG
                ▪️SAMSUNG S25 - $750
                WHITE

                ► MOTOROLA
                ▪️MOTOROLA G17 - $175
                PINK
                """;

        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rt).ignoreExpectOrder(true).build();
        PriceListNormalizerService parallelService = new PriceListNormalizerService(
                objectMapper, rt, API_URL, MODEL, API_KEY, 3, 4);

        try {
            String iphoneResp = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "finish_reason", "stop",
                            "message", Map.of("role", "assistant",
                                    "content", "{\"groups\":[{\"c\":\"IPHONE\",\"items\":[{\"n\":\"IPHONE 15\",\"p\":690,\"v\":[\"BLACK\"],\"note\":null}]}]}")))));
            String samsungResp = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "finish_reason", "stop",
                            "message", Map.of("role", "assistant",
                                    "content", "{\"groups\":[{\"c\":\"SAMSUNG\",\"items\":[{\"n\":\"SAMSUNG S25\",\"p\":750,\"v\":[\"WHITE\"],\"note\":null}]}]}")))));
            String motoResp = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "finish_reason", "stop",
                            "message", Map.of("role", "assistant",
                                    "content", "{\"groups\":[{\"c\":\"MOTOROLA\",\"items\":[{\"n\":\"MOTOROLA G17\",\"p\":175,\"v\":[\"PINK\"],\"note\":null}]}]}")))));

            server.expect(requestTo(API_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> assertTrue(request.getBody().toString().contains("► IPHONE")))
                    .andRespond(withSuccess(iphoneResp, MediaType.APPLICATION_JSON));
            server.expect(requestTo(API_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> assertTrue(request.getBody().toString().contains("► SAMSUNG")))
                    .andRespond(withSuccess(samsungResp, MediaType.APPLICATION_JSON));
            server.expect(requestTo(API_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> assertTrue(request.getBody().toString().contains("► MOTOROLA")))
                    .andRespond(withSuccess(motoResp, MediaType.APPLICATION_JSON));

            List<Product> products = parallelService.normalize(input);

            server.verify();
            assertEquals(3, products.size());
            assertEquals("IPHONE 15 BLACK", products.get(0).getName());
            assertEquals("SAMSUNG S25 WHITE", products.get(1).getName());
            assertEquals("MOTOROLA G17 PINK", products.get(2).getName());
        } finally {
            parallelService.shutdown();
        }
    }

    @Test
    void normalize_ShouldFailAtomicallyWhenAnyParallelChunkFails() throws Exception {
        String input = """
                ► IPHONE
                ▪️IPHONE 15 - $690
                BLACK

                ► SAMSUNG
                ▪️SAMSUNG S25 - $750
                WHITE
                """;

        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rt).ignoreExpectOrder(true).build();
        PriceListNormalizerService parallelService = new PriceListNormalizerService(
                objectMapper, rt, API_URL, MODEL, API_KEY, 2, 4);

        try {
            String iphoneResp = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "finish_reason", "stop",
                            "message", Map.of("role", "assistant",
                                    "content", "{\"groups\":[{\"c\":\"IPHONE\",\"items\":[{\"n\":\"IPHONE 15\",\"p\":690,\"v\":null,\"note\":null}]}]}")))));

            server.expect(requestTo(API_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> assertTrue(request.getBody().toString().contains("► IPHONE")))
                    .andRespond(withSuccess(iphoneResp, MediaType.APPLICATION_JSON));
            server.expect(requestTo(API_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> assertTrue(request.getBody().toString().contains("► SAMSUNG")))
                    .andRespond(withServerError());

            assertThrows(NormalizationException.class, () -> parallelService.normalize(input));
            server.verify();
        } finally {
            parallelService.shutdown();
        }
    }

    @Test
    void normalize_ShouldUseReasoningEffortAndOmitTemperatureForReasoningModels() throws Exception {
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(rt);
        PriceListNormalizerService gpt6Service = new PriceListNormalizerService(
                objectMapper, rt, API_URL, "gpt-6-luna", API_KEY, "none", 8, 60);

        try {
            String openAiResponse = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "finish_reason", "stop",
                            "message", Map.of("role", "assistant",
                                    "content", "{\"groups\":[{\"c\":\"IPHONE\",\"items\":[{\"n\":\"IPHONE 15\",\"p\":690,\"v\":null,\"note\":null}]}]}")))));

            server.expect(requestTo(API_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> {
                        JsonNode body = objectMapper.readTree(request.getBody().toString());
                        assertEquals("gpt-6-luna", body.path("model").asText());
                        assertEquals("none", body.path("reasoning_effort").asText());
                        assertFalse(body.has("temperature"));
                    })
                    .andRespond(withSuccess(openAiResponse, MediaType.APPLICATION_JSON));

            List<Product> products = gpt6Service.normalize("▪️IPHONE 15 - $690");

            server.verify();
            assertEquals(1, products.size());
            assertEquals("IPHONE 15", products.get(0).getName());
        } finally {
            gpt6Service.shutdown();
        }
    }

    @Test
    void normalize_ShouldSendLowReasoningEffortAndMaxCompletionTokensForGroqGptOss() throws Exception {
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(rt);
        PriceListNormalizerService groqService = new PriceListNormalizerService(
                objectMapper, rt, "https://api.groq.com/openai/v1/chat/completions",
                "openai/gpt-oss-20b", "gsk-test-key", "none", 4, 60);

        try {
            String groqResponse = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "finish_reason", "stop",
                            "message", Map.of("role", "assistant",
                                    "content", "{\"groups\":[{\"c\":\"IPHONE\",\"items\":[{\"n\":\"IPHONE 15\",\"p\":690,\"v\":null,\"note\":null}]}]}")))));

            server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> {
                        JsonNode body = objectMapper.readTree(request.getBody().toString());
                        assertEquals("openai/gpt-oss-20b", body.path("model").asText());
                        assertEquals("low", body.path("reasoning_effort").asText());
                        assertEquals(16384, body.path("max_completion_tokens").asInt());
                        assertFalse(body.has("temperature"));
                    })
                    .andRespond(withSuccess(groqResponse, MediaType.APPLICATION_JSON));

            List<Product> products = groqService.normalize("▪️IPHONE 15 - $690");

            server.verify();
            assertEquals(1, products.size());
            assertEquals("IPHONE 15", products.get(0).getName());
        } finally {
            groqService.shutdown();
        }
    }

    @Test
    void normalize_ShouldRetryAndSucceedOnJsonValidateFailed() throws Exception {
        String groqUrl = "https://api.groq.com/openai/v1/chat/completions";
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(rt);
        PriceListNormalizerService retryService = new PriceListNormalizerService(
                objectMapper, rt, groqUrl, "openai/gpt-oss-120b", "gsk-test-key",
                "low", 16384, 1, 60, 2, 0L);

        try {
            String failedJsonError = "{\"error\":{\"message\":\"Failed to generate JSON.\",\"code\":\"json_validate_failed\"}}";
            String groqResponse = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "finish_reason", "stop",
                            "message", Map.of("role", "assistant",
                                    "content", "{\"groups\":[{\"c\":\"IPHONE\",\"items\":[{\"n\":\"IPHONE 15\",\"p\":690,\"v\":null,\"note\":null}]}]}")))));

            server.expect(requestTo(groqUrl))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON).body(failedJsonError));
            server.expect(requestTo(groqUrl))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withSuccess(groqResponse, MediaType.APPLICATION_JSON));

            List<Product> products = retryService.normalize("▪️IPHONE 15 - $690");

            server.verify();
            assertEquals(1, products.size());
            assertEquals("IPHONE 15", products.get(0).getName());
        } finally {
            retryService.shutdown();
        }
    }

    @Test
    void normalize_ShouldFailAfterExhaustingRetriesOnJsonValidateFailed() {
        String groqUrl = "https://api.groq.com/openai/v1/chat/completions";
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(rt);
        PriceListNormalizerService retryService = new PriceListNormalizerService(
                objectMapper, rt, groqUrl, "openai/gpt-oss-120b", "gsk-test-key",
                "low", 16384, 1, 60, 1, 0L);

        try {
            String failedJsonError = "{\"error\":{\"message\":\"Failed to generate JSON.\",\"code\":\"json_validate_failed\"}}";
            server.expect(requestTo(groqUrl))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON).body(failedJsonError));
            server.expect(requestTo(groqUrl))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON).body(failedJsonError));

            assertThrows(NormalizationException.class, () -> retryService.normalize("▪️IPHONE 15 - $690"));
            server.verify();
        } finally {
            retryService.shutdown();
        }
    }

    @Test
    void normalize_ShouldNotRetryOnNonRetryableClientErrors() {
        String groqUrl = "https://api.groq.com/openai/v1/chat/completions";
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(rt);
        PriceListNormalizerService retryService = new PriceListNormalizerService(
                objectMapper, rt, groqUrl, "openai/gpt-oss-120b", "gsk-test-key",
                "low", 16384, 1, 60, 2, 0L);

        try {
            server.expect(requestTo(groqUrl))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withStatus(HttpStatus.NOT_FOUND));

            assertThrows(NormalizationException.class, () -> retryService.normalize("▪️IPHONE 15 - $690"));
            server.verify();
        } finally {
            retryService.shutdown();
        }
    }
}
