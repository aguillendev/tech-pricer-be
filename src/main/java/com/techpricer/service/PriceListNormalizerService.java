package com.techpricer.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpricer.model.Product;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Normaliza listas de precios en texto crudo (ej. mensajes de WhatsApp de proveedores)
 * utilizando la API de OpenAI (Chat Completions con Structured Outputs estricto),
 * chunking en paralelo por bloques de categorías y expansión de variantes en Java.
 */
@Service
@Slf4j
public class PriceListNormalizerService {

    private static final String DEFAULT_REASONING_EFFORT = "none";
    private static final int DEFAULT_MAX_COMPLETION_TOKENS = 16384;
    private static final int DEFAULT_MAX_CHUNKS = 8;
    private static final int DEFAULT_MIN_LINES_TO_CHUNK = 60;
    private static final int DEFAULT_MAX_RETRIES = 2;
    private static final long DEFAULT_RETRY_DELAY_MS = 300L;

    private static final String SYSTEM_PROMPT = """
            Sos un extractor y normalizador estricto de listas de precios de tecnología en español/inglés.
            Tu única tarea es convertir el texto crudo del proveedor en un objeto JSON {"groups": [...]}.

            Estructura de salida:
            - "groups": arreglo de categorías, cada una con {"c": "<categoría limpia>", "items": [...]}.
            - "c": título limpio de la sección (sin "►", asteriscos ni emojis). Si no hay categoría previa, usá "".
            - Cada elemento de "items" representa una línea de producto:
              - "n": nombre base limpio del producto (sin "*", "_", "~", emojis decorativos, notas mayoristas tipo "(x 10 uni 22 uss)", ni la nota final).
              - "p": precio en USD como número positivo (ej. "$2.700" -> 2700, "$2.700,50" -> 2700.5, "$625.0" -> 625).
              - "v": arreglo de variantes/colores SOLO cuando comparten el mismo precio "p" (ej. ["BLACK", "BLUE"] o ["PINK 87% A", "PINK 89% A"]). Usá null si no hay variantes.
                NO separes colores compuestos sin espacios alrededor de "/", ej. "GREEN/AZULADO" -> "GREEN AZULADO".
              - "note": nota corta final del producto sin asteriscos ni paréntesis redundantes (ej. "S/CARG", "LOC", "ULTIMO"). Usá null si no hay nota.

            Reglas obligatorias:
            1. Extraé TODOS los productos que tengan precio en USD. No inventes productos ni omitas ninguno.
            2. Ignorá saludos, horarios, avisos de pagos, reglas de envío, condiciones de garantía y cualquier texto que no sea un producto.
            3. Si las variantes de una misma línea tienen precios distintos (ej. "ORANGE ($1400) / BLUE ($1410)"), devolvé ítems separados en "items" incluyendo el color en "n" y su propio "p", con "v": null.
            4. Preservá duplicados reales del proveedor si aparecen como líneas separadas (por ejemplo, mismo modelo con distinto precio).
            """;

    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final String apiUrl;
    private final String model;
    private final String apiKey;
    private final String reasoningEffort;
    private final int maxCompletionTokens;
    private final int maxChunks;
    private final int minLinesToChunk;
    private final int maxRetries;
    private final long retryDelayMs;
    private final ExecutorService executorService;

    @Autowired
    public PriceListNormalizerService(
            ObjectMapper objectMapper,
            @Value("${app.llm.api-url:https://api.openai.com/v1/chat/completions}") String apiUrl,
            @Value("${app.llm.model:openai/gpt-oss-120b}") String model,
            @Value("${app.llm.api-key:}") String apiKey,
            @Value("${app.llm.reasoning-effort:" + DEFAULT_REASONING_EFFORT + "}") String reasoningEffort,
            @Value("${app.llm.max-completion-tokens:" + DEFAULT_MAX_COMPLETION_TOKENS + "}") int maxCompletionTokens,
            @Value("${app.llm.max-chunks:" + DEFAULT_MAX_CHUNKS + "}") int maxChunks,
            @Value("${app.llm.min-lines-to-chunk:" + DEFAULT_MIN_LINES_TO_CHUNK + "}") int minLinesToChunk,
            @Value("${app.llm.max-retries:" + DEFAULT_MAX_RETRIES + "}") int maxRetries,
            @Value("${app.llm.connect-timeout-ms:10000}") int connectTimeoutMs,
            @Value("${app.llm.read-timeout-ms:55000}") int readTimeoutMs) {
        this(
                objectMapper,
                buildRestTemplate(connectTimeoutMs, readTimeoutMs),
                apiUrl,
                model,
                apiKey,
                reasoningEffort,
                maxCompletionTokens,
                maxChunks,
                minLinesToChunk,
                maxRetries,
                DEFAULT_RETRY_DELAY_MS);
    }

    PriceListNormalizerService(
            ObjectMapper objectMapper,
            RestTemplate restTemplate,
            String apiUrl,
            String model,
            String apiKey) {
        this(objectMapper, restTemplate, apiUrl, model, apiKey,
                DEFAULT_REASONING_EFFORT, DEFAULT_MAX_COMPLETION_TOKENS,
                DEFAULT_MAX_CHUNKS, DEFAULT_MIN_LINES_TO_CHUNK, 0, 0L);
    }

    PriceListNormalizerService(
            ObjectMapper objectMapper,
            RestTemplate restTemplate,
            String apiUrl,
            String model,
            String apiKey,
            int maxChunks,
            int minLinesToChunk) {
        this(objectMapper, restTemplate, apiUrl, model, apiKey,
                DEFAULT_REASONING_EFFORT, DEFAULT_MAX_COMPLETION_TOKENS,
                maxChunks, minLinesToChunk, 0, 0L);
    }

    PriceListNormalizerService(
            ObjectMapper objectMapper,
            RestTemplate restTemplate,
            String apiUrl,
            String model,
            String apiKey,
            String reasoningEffort,
            int maxChunks,
            int minLinesToChunk) {
        this(objectMapper, restTemplate, apiUrl, model, apiKey,
                reasoningEffort, DEFAULT_MAX_COMPLETION_TOKENS,
                maxChunks, minLinesToChunk, 0, 0L);
    }

    PriceListNormalizerService(
            ObjectMapper objectMapper,
            RestTemplate restTemplate,
            String apiUrl,
            String model,
            String apiKey,
            String reasoningEffort,
            int maxCompletionTokens,
            int maxChunks,
            int minLinesToChunk) {
        this(objectMapper, restTemplate, apiUrl, model, apiKey,
                reasoningEffort, maxCompletionTokens,
                maxChunks, minLinesToChunk, 0, 0L);
    }

    PriceListNormalizerService(
            ObjectMapper objectMapper,
            RestTemplate restTemplate,
            String apiUrl,
            String model,
            String apiKey,
            String reasoningEffort,
            int maxCompletionTokens,
            int maxChunks,
            int minLinesToChunk,
            int maxRetries,
            long retryDelayMs) {
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
        this.apiUrl = apiUrl;
        this.model = model;
        this.apiKey = apiKey;
        this.reasoningEffort = reasoningEffort;
        this.maxCompletionTokens = maxCompletionTokens;
        this.maxChunks = Math.max(1, maxChunks);
        this.minLinesToChunk = Math.max(1, minLinesToChunk);
        this.maxRetries = Math.max(0, maxRetries);
        this.retryDelayMs = Math.max(0L, retryDelayMs);
        this.executorService = buildExecutorService(this.maxChunks);
    }

    private static RestTemplate buildRestTemplate(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return new RestTemplate(factory);
    }

    private static ExecutorService buildExecutorService(int poolSize) {
        AtomicInteger threadIndex = new AtomicInteger(1);
        return Executors.newFixedThreadPool(poolSize, runnable -> {
            Thread thread = new Thread(runnable, "llm-normalizer-" + threadIndex.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    public void shutdown() {
        executorService.shutdownNow();
    }

    /**
     * Indica si la API key de OpenAI está configurada.
     */
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    /**
     * Normaliza una lista de precios en texto crudo (o envuelta en {"data": "..."})
     * y devuelve la lista estructurada y expandida de {@link Product}.
     */
    public List<Product> normalize(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return Collections.emptyList();
        }

        String unwrappedText = unwrapJsonDataIfPresent(rawText);
        if (unwrappedText.isBlank()) {
            return Collections.emptyList();
        }

        if (!isConfigured()) {
            throw new NormalizationException(
                    "La API key del modelo LLM (GROQ_API_KEY) no está configurada.");
        }

        List<String> chunks = splitIntoChunks(unwrappedText, maxChunks, minLinesToChunk);
        long startMs = System.currentTimeMillis();

        List<Product> products;
        if (chunks.size() == 1) {
            log.info("[PriceListNormalizer] Normalizando lista con modelo '{}'", model);
            products = normalizeSingleChunk(chunks.get(0), 1, 1);
        } else {
            log.info("[PriceListNormalizer] Normalizando lista en {} bloques en paralelo con modelo '{}'",
                    chunks.size(), model);
            products = normalizeChunksInParallel(chunks);
        }

        long elapsedMs = System.currentTimeMillis() - startMs;
        log.info("[PriceListNormalizer] Se normalizaron {} productos ({} bloque/s) con modelo '{}' en {} ms",
                products.size(), chunks.size(), model, elapsedMs);
        return products;
    }

    private List<Product> normalizeChunksInParallel(List<String> chunks) {
        int totalChunks = chunks.size();
        List<CompletableFuture<List<Product>>> futures = new ArrayList<>(totalChunks);

        for (int i = 0; i < totalChunks; i++) {
            final int chunkIndex = i + 1;
            final String chunkText = chunks.get(i);
            futures.add(CompletableFuture.supplyAsync(
                    () -> normalizeSingleChunk(chunkText, chunkIndex, totalChunks),
                    executorService));
        }

        List<Product> merged = new ArrayList<>();
        try {
            for (CompletableFuture<List<Product>> future : futures) {
                merged.addAll(future.join());
            }
            return merged;
        } catch (CompletionException e) {
            futures.forEach(f -> f.cancel(true));
            Throwable cause = e.getCause();
            if (cause instanceof NormalizationException ne) {
                throw ne;
            }
            throw new NormalizationException(
                    "Error al normalizar uno de los bloques de la lista con el modelo LLM.", cause != null ? cause : e);
        } catch (RuntimeException e) {
            futures.forEach(f -> f.cancel(true));
            throw e;
        }
    }

    private List<Product> normalizeSingleChunk(String chunkText, int chunkIndex, int totalChunks) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        Map<String, Object> requestBody = buildRequestBody(chunkText);
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);

        int totalAttempts = 1 + maxRetries;
        for (int attempt = 1; attempt <= totalAttempts; attempt++) {
            boolean canRetry = attempt < totalAttempts;
            try {
                long chunkStartMs = System.currentTimeMillis();
                ResponseEntity<String> response = restTemplate.exchange(apiUrl, HttpMethod.POST, entity, String.class);
                String responseBody = response.getBody();
                if (responseBody == null || responseBody.isBlank()) {
                    throw new NormalizationException(
                            String.format("El modelo LLM devolvió una respuesta vacía en el bloque %d/%d.", chunkIndex, totalChunks));
                }
                List<Product> products = parseOpenAiResponse(responseBody);
                if (totalChunks > 1) {
                    log.info("[PriceListNormalizer] Bloque {}/{}: {} productos en {} ms",
                            chunkIndex, totalChunks, products.size(), System.currentTimeMillis() - chunkStartMs);
                }
                return products;
            } catch (NormalizationException e) {
                throw e;
            } catch (HttpClientErrorException e) {
                if (canRetry && isJsonValidateFailed(e)) {
                    log.warn("[PriceListNormalizer] Intento {}/{} falló en bloque {}/{} por json_validate_failed con modelo '{}'. Reintentando...",
                            attempt, totalAttempts, chunkIndex, totalChunks, model);
                    sleepBeforeRetry();
                    continue;
                }
                log.error("[PriceListNormalizer] Error HTTP en bloque {}/{} con modelo '{}': {}",
                        chunkIndex, totalChunks, model, e.getMessage());
                throw new NormalizationException("Error al comunicarse con el servicio LLM para normalizar la lista.", e);
            } catch (HttpServerErrorException e) {
                if (canRetry) {
                    log.warn("[PriceListNormalizer] Intento {}/{} falló en bloque {}/{} por error del servidor ({}). Reintentando...",
                            attempt, totalAttempts, chunkIndex, totalChunks, e.getStatusCode());
                    sleepBeforeRetry();
                    continue;
                }
                log.error("[PriceListNormalizer] Error HTTP en bloque {}/{} con modelo '{}': {}",
                        chunkIndex, totalChunks, model, e.getMessage());
                throw new NormalizationException("Error al comunicarse con el servicio LLM para normalizar la lista.", e);
            } catch (RestClientException e) {
                log.error("[PriceListNormalizer] Error HTTP en bloque {}/{} con modelo '{}': {}",
                        chunkIndex, totalChunks, model, e.getMessage());
                throw new NormalizationException("Error al comunicarse con el servicio LLM para normalizar la lista.", e);
            } catch (IOException e) {
                if (canRetry) {
                    log.warn("[PriceListNormalizer] Intento {}/{} falló en bloque {}/{} por JSON inválido del modelo '{}'. Reintentando...",
                            attempt, totalAttempts, chunkIndex, totalChunks, model);
                    sleepBeforeRetry();
                    continue;
                }
                log.error("[PriceListNormalizer] Error al parsear JSON en bloque {}/{} con modelo '{}': {}",
                        chunkIndex, totalChunks, model, e.getMessage());
                throw new NormalizationException("La respuesta del modelo LLM no pudo interpretarse como JSON válido.", e);
            }
        }
        throw new NormalizationException("No se pudo normalizar el bloque luego de agotar los reintentos.");
    }

    private static boolean isJsonValidateFailed(HttpClientErrorException e) {
        return e.getStatusCode().value() == HttpStatus.BAD_REQUEST.value()
                && e.getResponseBodyAsString().contains("json_validate_failed");
    }

    private void sleepBeforeRetry() {
        if (retryDelayMs <= 0L) {
            return;
        }
        try {
            Thread.sleep(retryDelayMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new NormalizationException("Reintento interrumpido mientras se esperaba al modelo LLM.", ie);
        }
    }

    /**
     * Divide el texto en bloques balanceados de tamaño parecido, respetando límites de categorías
     * (► / ▶) o párrafos (líneas en blanco). Si una sola categoría es demasiado grande, la subdivide
     * anteponiendo su encabezado a cada sub-bloque para no perder el contexto de categoría.
     */
    static List<String> splitIntoChunks(String text, int maxChunks, int minLinesToChunk) {
        if (text == null || text.isBlank()) {
            return Collections.emptyList();
        }
        if (maxChunks <= 1) {
            return List.of(text);
        }

        String[] lines = text.split("\\r?\\n");
        int totalNonBlank = countNonBlankLines(lines);
        if (totalNonBlank < minLinesToChunk) {
            return List.of(text);
        }

        boolean hasCategoryHeaders = false;
        for (String line : lines) {
            if (isCategoryHeader(line)) {
                hasCategoryHeaders = true;
                break;
            }
        }

        int targetChunkLines = (int) Math.ceil((double) totalNonBlank / maxChunks);
        int oversizeThreshold = Math.max(minLinesToChunk, (int) Math.ceil(targetChunkLines * 1.4));

        List<ChunkUnit> units = hasCategoryHeaders
                ? buildCategoryUnits(lines, oversizeThreshold, targetChunkLines)
                : buildParagraphUnits(lines, targetChunkLines);

        if (units.size() <= 1) {
            return List.of(text);
        }

        return packUnitsIntoChunks(units, maxChunks);
    }

    private static List<ChunkUnit> buildCategoryUnits(String[] lines, int oversizeThreshold, int targetChunkLines) {
        List<List<String>> sections = new ArrayList<>();
        List<String> current = new ArrayList<>();

        for (String line : lines) {
            if (isCategoryHeader(line) && hasNonBlankLines(current)) {
                sections.add(current);
                current = new ArrayList<>();
            }
            current.add(line);
        }
        if (hasNonBlankLines(current)) {
            sections.add(current);
        }

        List<ChunkUnit> units = new ArrayList<>();
        for (List<String> section : sections) {
            int nonBlank = countNonBlankLines(section);
            if (nonBlank <= oversizeThreshold) {
                units.add(new ChunkUnit(String.join("\n", section).trim(), nonBlank));
                continue;
            }

            // Subdividir categoría muy grande conservando su encabezado en cada sub-bloque
            int headerIdx = findFirstCategoryHeaderIndex(section);
            String headerLine = headerIdx >= 0 ? section.get(headerIdx) : null;
            List<String> bodyLines = headerIdx >= 0
                    ? section.subList(headerIdx + 1, section.size())
                    : section;

            List<ChunkUnit> bodyUnits = buildParagraphUnits(
                    bodyLines.toArray(new String[0]), Math.max(1, targetChunkLines - (headerLine != null ? 1 : 0)));

            for (ChunkUnit bodyUnit : bodyUnits) {
                if (headerLine != null) {
                    units.add(new ChunkUnit(headerLine + "\n" + bodyUnit.text(), bodyUnit.nonBlankLines() + 1));
                } else {
                    units.add(bodyUnit);
                }
            }
        }
        return units;
    }

    private static List<ChunkUnit> buildParagraphUnits(String[] lines, int targetLines) {
        List<List<String>> paragraphs = new ArrayList<>();
        List<String> current = new ArrayList<>();

        for (String line : lines) {
            if (line.trim().isEmpty()) {
                if (!current.isEmpty()) {
                    paragraphs.add(current);
                    current = new ArrayList<>();
                }
            } else {
                current.add(line);
            }
        }
        if (!current.isEmpty()) {
            paragraphs.add(current);
        }

        List<ChunkUnit> units = new ArrayList<>();
        StringBuilder acc = new StringBuilder();
        int accLines = 0;

        for (List<String> paragraph : paragraphs) {
            int pSize = paragraph.size();
            if (pSize > targetLines) {
                if (accLines > 0) {
                    units.add(new ChunkUnit(acc.toString().trim(), accLines));
                    acc.setLength(0);
                    accLines = 0;
                }
                // Párrafo sin líneas en blanco más grande que el objetivo: cortar por líneas
                for (int i = 0; i < pSize; i += targetLines) {
                    int end = Math.min(pSize, i + targetLines);
                    units.add(new ChunkUnit(String.join("\n", paragraph.subList(i, end)), end - i));
                }
                continue;
            }

            if (accLines > 0 && accLines + pSize > targetLines) {
                units.add(new ChunkUnit(acc.toString().trim(), accLines));
                acc.setLength(0);
                accLines = 0;
            }
            if (acc.length() > 0) {
                acc.append("\n\n");
            }
            acc.append(String.join("\n", paragraph));
            accLines += pSize;
        }

        if (accLines > 0) {
            units.add(new ChunkUnit(acc.toString().trim(), accLines));
        }
        return units;
    }

    private static List<String> packUnitsIntoChunks(List<ChunkUnit> units, int maxChunks) {
        int remainingLines = 0;
        for (ChunkUnit unit : units) {
            remainingLines += unit.nonBlankLines();
        }

        List<String> chunks = new ArrayList<>();
        StringBuilder currentChunk = new StringBuilder();
        int currentLines = 0;

        for (ChunkUnit unit : units) {
            int remainingChunks = maxChunks - chunks.size();
            int dynamicTarget = (int) Math.ceil((double) remainingLines / remainingChunks);

            boolean shouldFlush = currentLines > 0
                    && remainingChunks > 1
                    && currentLines + unit.nonBlankLines() > dynamicTarget
                    && (currentLines >= dynamicTarget * 0.6 || unit.nonBlankLines() > dynamicTarget);

            if (shouldFlush) {
                chunks.add(currentChunk.toString().trim());
                currentChunk.setLength(0);
                currentLines = 0;
            }

            if (currentChunk.length() > 0) {
                currentChunk.append("\n\n");
            }
            currentChunk.append(unit.text());
            currentLines += unit.nonBlankLines();
            remainingLines -= unit.nonBlankLines();
        }

        if (currentChunk.length() > 0) {
            chunks.add(currentChunk.toString().trim());
        }
        return chunks;
    }

    private static boolean isCategoryHeader(String line) {
        if (line == null) {
            return false;
        }
        String trimmed = line.trim();
        return trimmed.startsWith("►") || trimmed.startsWith("▶");
    }

    private static int findFirstCategoryHeaderIndex(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            if (isCategoryHeader(lines.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static int countNonBlankLines(String[] lines) {
        int count = 0;
        for (String line : lines) {
            if (line != null && !line.trim().isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private static int countNonBlankLines(List<String> lines) {
        int count = 0;
        for (String line : lines) {
            if (line != null && !line.trim().isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private static boolean hasNonBlankLines(List<String> lines) {
        return countNonBlankLines(lines) > 0;
    }

    private String unwrapJsonDataIfPresent(String rawText) {
        if (rawText.trim().startsWith("{")) {
            try {
                JsonNode jsonNode = objectMapper.readTree(rawText);
                if (jsonNode.has("data")) {
                    return jsonNode.get("data").asText();
                }
            } catch (IOException e) {
                log.warn("[PriceListNormalizer] No se pudo parsear rawText como JSON, se trata como texto plano", e);
            }
        }
        return rawText;
    }

    private Map<String, Object> buildRequestBody(String text) {
        Map<String, Object> itemProperties = new LinkedHashMap<>();
        itemProperties.put("n", Map.of("type", "string"));
        itemProperties.put("p", Map.of("type", "number"));
        itemProperties.put("v", Map.of(
                "type", List.of("array", "null"),
                "items", Map.of("type", "string")));
        itemProperties.put("note", Map.of("type", List.of("string", "null")));

        Map<String, Object> itemSchema = new LinkedHashMap<>();
        itemSchema.put("type", "object");
        itemSchema.put("properties", itemProperties);
        itemSchema.put("required", List.of("n", "p", "v", "note"));
        itemSchema.put("additionalProperties", false);

        Map<String, Object> groupProperties = new LinkedHashMap<>();
        groupProperties.put("c", Map.of("type", "string"));
        groupProperties.put("items", Map.of(
                "type", "array",
                "items", itemSchema));

        Map<String, Object> groupSchema = new LinkedHashMap<>();
        groupSchema.put("type", "object");
        groupSchema.put("properties", groupProperties);
        groupSchema.put("required", List.of("c", "items"));
        groupSchema.put("additionalProperties", false);

        Map<String, Object> rootSchema = new LinkedHashMap<>();
        rootSchema.put("type", "object");
        rootSchema.put("properties", Map.of("groups", Map.of(
                "type", "array",
                "items", groupSchema)));
        rootSchema.put("required", List.of("groups"));
        rootSchema.put("additionalProperties", false);

        Map<String, Object> jsonSchema = new LinkedHashMap<>();
        jsonSchema.put("name", "price_list_normalization");
        jsonSchema.put("strict", true);
        jsonSchema.put("schema", rootSchema);

        Map<String, Object> responseFormat = new LinkedHashMap<>();
        responseFormat.put("type", "json_schema");
        responseFormat.put("json_schema", jsonSchema);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        if (isReasoningModel(model)) {
            String effectiveEffort = resolveReasoningEffort();
            if (effectiveEffort != null) {
                body.put("reasoning_effort", effectiveEffort);
            }
        } else {
            body.put("temperature", 0);
        }
        if (maxCompletionTokens > 0) {
            body.put("max_completion_tokens", maxCompletionTokens);
        }
        body.put("messages", List.of(
                Map.of("role", "system", "content", SYSTEM_PROMPT),
                Map.of("role", "user", "content", text)));
        body.put("response_format", responseFormat);
        return body;
    }

    private String resolveReasoningEffort() {
        if (reasoningEffort == null || reasoningEffort.isBlank()) {
            return null;
        }
        String effort = reasoningEffort.trim().toLowerCase();
        if (model != null && model.toLowerCase().contains("gpt-oss")
                && ("none".equals(effort) || "minimal".equals(effort))) {
            return "low";
        }
        return reasoningEffort.trim();
    }

    private static boolean isReasoningModel(String modelName) {
        if (modelName == null) {
            return false;
        }
        String normalized = modelName.trim().toLowerCase();
        return normalized.startsWith("gpt-5")
                || normalized.startsWith("gpt-6")
                || normalized.startsWith("o1")
                || normalized.startsWith("o3")
                || normalized.startsWith("o4")
                || normalized.contains("gpt-oss");
    }

    private List<Product> parseOpenAiResponse(String responseBody) throws IOException {
        JsonNode root = objectMapper.readTree(responseBody);
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw new NormalizationException("La respuesta del modelo LLM no contiene choices.");
        }

        JsonNode firstChoice = choices.get(0);
        String finishReason = firstChoice.path("finish_reason").asText("");
        if ("length".equalsIgnoreCase(finishReason)) {
            throw new NormalizationException("La respuesta del modelo se truncó por límite de tokens (length).");
        }

        JsonNode message = firstChoice.path("message");
        String refusal = message.path("refusal").isNull() ? "" : message.path("refusal").asText("");
        if (!refusal.isBlank()) {
            throw new NormalizationException("El modelo rechazó la solicitud: " + refusal);
        }

        JsonNode contentNode = message.path("content");
        if (contentNode.isMissingNode() || contentNode.isNull() || contentNode.asText().isBlank()) {
            throw new NormalizationException("La respuesta del modelo LLM no contiene contenido estructurado.");
        }

        NormalizedResponseDto parsed = objectMapper.readValue(contentNode.asText(), NormalizedResponseDto.class);
        if (parsed == null || parsed.groups() == null || parsed.groups().isEmpty()) {
            return Collections.emptyList();
        }

        List<Product> products = new ArrayList<>();
        for (CategoryGroupDto group : parsed.groups()) {
            if (group == null || group.items() == null || group.items().isEmpty()) {
                continue;
            }
            String category = group.c() != null ? group.c().trim() : "";

            for (CompactItemDto item : group.items()) {
                if (item == null
                        || item.n() == null || item.n().isBlank()
                        || item.p() == null || item.p() <= 0 || !Double.isFinite(item.p())) {
                    log.warn("[PriceListNormalizer] Producto descartado por datos inválidos: {}", item);
                    continue;
                }

                String baseName = item.n().trim();
                String noteSuffix = formatNoteSuffix(item.note());
                List<String> variants = extractValidVariants(item.v());

                if (variants.isEmpty()) {
                    products.add(Product.builder()
                            .name(baseName + noteSuffix)
                            .originalPriceUsd(item.p())
                            .category(category)
                            .build());
                } else {
                    for (String variant : variants) {
                        products.add(Product.builder()
                                .name(baseName + " " + variant + noteSuffix)
                                .originalPriceUsd(item.p())
                                .category(category)
                                .build());
                    }
                }
            }
        }
        return products;
    }

    private static String formatNoteSuffix(String rawNote) {
        if (rawNote == null || rawNote.isBlank()) {
            return "";
        }
        String cleanNote = rawNote.trim().replaceAll("\\*", "").trim();
        if (cleanNote.isEmpty()) {
            return "";
        }
        if (cleanNote.startsWith("(") && cleanNote.endsWith(")")) {
            return " " + cleanNote;
        }
        return " (" + cleanNote + ")";
    }

    private static List<String> extractValidVariants(List<String> rawVariants) {
        if (rawVariants == null || rawVariants.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> variants = new ArrayList<>(rawVariants.size());
        for (String v : rawVariants) {
            if (v != null && !v.isBlank()) {
                variants.add(v.trim());
            }
        }
        return variants;
    }

    private record ChunkUnit(String text, int nonBlankLines) {
    }

    private record NormalizedResponseDto(List<CategoryGroupDto> groups) {
    }

    private record CategoryGroupDto(String c, List<CompactItemDto> items) {
    }

    private record CompactItemDto(String n, Double p, List<String> v, String note) {
    }

    public static class NormalizationException extends RuntimeException {
        public NormalizationException(String message) {
            super(message);
        }

        public NormalizationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
