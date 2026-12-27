package com.techpricer.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpricer.model.GlobalConfig;
import com.techpricer.model.Product;
import com.techpricer.repository.GlobalConfigRepository;
import com.techpricer.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private GlobalConfigRepository configRepository;

    @Mock
    private ProfitRuleService profitRuleService;

    @Mock
    private PriceListNormalizerService normalizerService;

    @Mock
    private ObjectMapper objectMapper;

    @InjectMocks
    private ProductService productService;

    @Test
    void importProducts_ShouldParseAndSaveValidLines() {
        String input = "► CELULARES\n" +
                "▪️IPHONE 15 128 GB - $ 625.0\n" +
                "▪️CASO 1 - $2.700\n" +
                "▪️CASO 2 - $ 2.700\n" +
                "▪️CASO 3 - $ 2700\n" +
                "▪️CASO 4 - $2700\n" +
                "▪️CASO 5 - $2700.00\n" +
                "▪️CASO 6 - $ 2.700.00\n" +
                "► Laptops\n" +
                "▪️MACBOOK AIR M1 - $ 900.5\n" +
                "▪️CARGADOR APPLE 20W USB-C ORIGINAL (x 10 uni 22 uss) - $ 25\n" +
                "▪️TELEVISOR HD 85 (x 8 un 50uss) - $ 2600\n" +
                "▪️OTRO PRODUCTO (x 3 uni 9 uss) - $ 15\n" +
                "▪️MACBOOK PRO 16 - $ 2.700,50\n" +
                "Simple Product, 100, Otros\n" +
                "CSV Thousand Product, $2.700, Otros"; // CSV Fallback

        productService.importProducts(input);

        verify(productRepository).deleteAllInBatch();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        List<Product> savedProducts = captor.getValue();
        assertEquals(14, savedProducts.size());

        // Check IPHONE
        Product p1 = savedProducts.get(0);
        assertEquals("IPHONE 15 128 GB", p1.getName());
        assertEquals(625.0, p1.getOriginalPriceUsd());

        // Check CASO 1: $2.700
        assertEquals("CASO 1", savedProducts.get(1).getName());
        assertEquals(2700.0, savedProducts.get(1).getOriginalPriceUsd());

        // Check CASO 2: $ 2.700
        assertEquals("CASO 2", savedProducts.get(2).getName());
        assertEquals(2700.0, savedProducts.get(2).getOriginalPriceUsd());

        // Check CASO 3: $ 2700
        assertEquals("CASO 3", savedProducts.get(3).getName());
        assertEquals(2700.0, savedProducts.get(3).getOriginalPriceUsd());

        // Check CASO 4: $2700
        assertEquals("CASO 4", savedProducts.get(4).getName());
        assertEquals(2700.0, savedProducts.get(4).getOriginalPriceUsd());

        // Check CASO 5: $2700.00
        assertEquals("CASO 5", savedProducts.get(5).getName());
        assertEquals(2700.0, savedProducts.get(5).getOriginalPriceUsd());

        // Check CASO 6: $ 2.700.00
        assertEquals("CASO 6", savedProducts.get(6).getName());
        assertEquals(2700.0, savedProducts.get(6).getOriginalPriceUsd());

        // Check MACBOOK
        assertEquals("MACBOOK AIR M1", savedProducts.get(7).getName());
        assertEquals(900.5, savedProducts.get(7).getOriginalPriceUsd());

        // Check CARGADOR
        assertEquals("CARGADOR APPLE 20W USB-C ORIGINAL", savedProducts.get(8).getName());
        assertEquals(25.0, savedProducts.get(8).getOriginalPriceUsd());

        // Check TELEVISOR
        assertEquals("TELEVISOR HD 85", savedProducts.get(9).getName());
        assertEquals(2600.0, savedProducts.get(9).getOriginalPriceUsd());

        // Check OTRO PRODUCTO
        assertEquals("OTRO PRODUCTO", savedProducts.get(10).getName());
        assertEquals(15.0, savedProducts.get(10).getOriginalPriceUsd());

        // Check MACBOOK PRO 16 ($ 2.700,50)
        assertEquals("MACBOOK PRO 16", savedProducts.get(11).getName());
        assertEquals(2700.5, savedProducts.get(11).getOriginalPriceUsd());

        // Check Simple Product
        assertEquals("Simple Product", savedProducts.get(12).getName());
        assertEquals(100.0, savedProducts.get(12).getOriginalPriceUsd());

        // Check CSV Thousand Product
        assertEquals("CSV Thousand Product", savedProducts.get(13).getName());
        assertEquals(2700.0, savedProducts.get(13).getOriginalPriceUsd());
    }

    @Test
    void parsePrice_ShouldSupportThousandSeparatorsAndDecimals() {
        // Los 6 casos consultados por el usuario:
        assertEquals(2700.0, ProductService.parsePrice("$2.700"));
        assertEquals(2700.0, ProductService.parsePrice("$ 2.700"));
        assertEquals(2700.0, ProductService.parsePrice("$ 2700"));
        assertEquals(2700.0, ProductService.parsePrice("$2700"));
        assertEquals(2700.0, ProductService.parsePrice("$2700.00"));
        assertEquals(2700.0, ProductService.parsePrice("$ 2.700.00"));

        // Otros casos de miles con punto
        assertEquals(2700.0, ProductService.parsePrice("2.700"));
        assertEquals(2700.0, ProductService.parsePrice("2.700,00"));
        assertEquals(2700.5, ProductService.parsePrice("2.700,50"));
        assertEquals(2700.5, ProductService.parsePrice("2.700,5"));
        assertEquals(1250000.0, ProductService.parsePrice("1.250.000"));
        assertEquals(1250000.75, ProductService.parsePrice("1.250.000,75"));

        // Decimales con punto (1 o 2 dígitos tras el punto)
        assertEquals(625.0, ProductService.parsePrice("625.0"));
        assertEquals(900.5, ProductService.parsePrice("900.5"));
        assertEquals(15.50, ProductService.parsePrice("15.50"));
        assertEquals(25.99, ProductService.parsePrice("$25.99"));

        // Coma exclusivamente como separador decimal:
        assertEquals(2700.5, ProductService.parsePrice("2.700,50"));
        assertEquals(2700.0, ProductService.parsePrice("2.700,00"));
        assertEquals(2700.5, ProductService.parsePrice("2700,50"));
        assertEquals(2700.0, ProductService.parsePrice("2700,00"));
        assertEquals(625.5, ProductService.parsePrice("625,50"));
        assertEquals(625.0, ProductService.parsePrice("625,0"));
        assertEquals(900.5, ProductService.parsePrice("900,5"));
        assertEquals(25.99, ProductService.parsePrice("$25,99"));
        assertEquals(2.7, ProductService.parsePrice("2,700")); // la coma actúa como decimal

        // Números enteros simples
        assertEquals(25.0, ProductService.parsePrice("25"));
        assertEquals(2600.0, ProductService.parsePrice("2600"));
    }

    @Test
    void importProducts_ShouldExpandColorVariants_FormatA() {
        // Format A: sub-line with individual prices per variant
        String input = "► CELULARES\n" +
                "▪️IPHONE 17 PRO MAX 256 GB (ESIM) - $1400 a$ 1410\n" +
                "ORANGE ($1400) / BLUE ($1410)";

        productService.importProducts(input);

        verify(productRepository).deleteAllInBatch();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        List<Product> savedProducts = captor.getValue();
        assertEquals(2, savedProducts.size(), "Should have 2 variant products (no parent)");

        Product orange = savedProducts.get(0);
        assertEquals("IPHONE 17 PRO MAX 256 GB (ESIM) ORANGE", orange.getName());
        assertEquals(1400.0, orange.getOriginalPriceUsd());
        assertEquals("CELULARES", orange.getCategory());

        Product blue = savedProducts.get(1);
        assertEquals("IPHONE 17 PRO MAX 256 GB (ESIM) BLUE", blue.getName());
        assertEquals(1410.0, blue.getOriginalPriceUsd());
        assertEquals("CELULARES", blue.getCategory());
    }

    @Test
    void importProducts_ShouldExpandPlainLabels_FormatB() {
        // Format B: sub-line with plain labels, price and note come from the parent line
        String input = "► CELULARES\n" +
                "▪️MOTOROLA G05 4/256 GB - $ 130 (S/CARG)\n" +
                "BLUE / GREEN";

        productService.importProducts(input);

        verify(productRepository).deleteAllInBatch();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        List<Product> savedProducts = captor.getValue();
        assertEquals(2, savedProducts.size(), "Should have 2 plain-label variants");

        Product blue = savedProducts.get(0);
        assertEquals("MOTOROLA G05 4/256 GB BLUE (S/CARG)", blue.getName());
        assertEquals(130.0, blue.getOriginalPriceUsd());

        Product green = savedProducts.get(1);
        assertEquals("MOTOROLA G05 4/256 GB GREEN (S/CARG)", green.getName());
        assertEquals(130.0, green.getOriginalPriceUsd());
    }

    @Test
    void importProducts_ShouldExpandInlineVariants_FormatC() {
        // Format C: variants listed inline in the same ▪️ line as the note
        String input = "► CELULARES\n" +
                "▪️MOTOROLA G05 4/256 GB - $ 140 BLUE / GREEN";

        productService.importProducts(input);

        verify(productRepository).deleteAllInBatch();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        List<Product> savedProducts = captor.getValue();
        assertEquals(2, savedProducts.size(), "Should have 2 inline variants");

        assertEquals("MOTOROLA G05 4/256 GB BLUE", savedProducts.get(0).getName());
        assertEquals(140.0, savedProducts.get(0).getOriginalPriceUsd());

        assertEquals("MOTOROLA G05 4/256 GB GREEN", savedProducts.get(1).getName());
        assertEquals(140.0, savedProducts.get(1).getOriginalPriceUsd());
    }

    @Test
    void importProducts_ShouldNotDoubleWrapParentheses() {
        // Regression: note "(S/CARG)" must not become "((S/CARG))"
        String input = "► CELULARES\n" +
                "▪️MOTOROLA G05 4/256 GB - $ 130 (S/CARG)";

        productService.importProducts(input);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        Product p = captor.getValue().get(0);
        assertEquals("MOTOROLA G05 4/256 GB (S/CARG)", p.getName());
    }

    @Test
    void importProducts_ShouldExpandSingleLabelSubLine() {
        // Single color on a sub-line with no slash separator
        String input = "► CELULARES\n" +
                "▪️SAMSUNG S25 ULTRA 12/256 GB - $ 945\n" +
                "GRAY";

        productService.importProducts(input);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        List<Product> saved = captor.getValue();
        assertEquals(1, saved.size());
        assertEquals("SAMSUNG S25 ULTRA 12/256 GB GRAY", saved.get(0).getName());
        assertEquals(945.0, saved.get(0).getOriginalPriceUsd());
    }

    @Test
    void importProducts_ShouldStripEmojiFromNote() {
        // Emoji in the note must be stripped; the color on the sub-line must be appended
        String input = "► CELULARES\n" +
                "▪️SAMSUNG A06 4/64 GB - $ 95 \uD83D\uDD25\n" +
                "BLACK";

        productService.importProducts(input);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        List<Product> saved = captor.getValue();
        assertEquals(1, saved.size());
        // No emoji in the name, color appended, no extra note
        assertEquals("SAMSUNG A06 4/64 GB BLACK", saved.get(0).getName());
        assertEquals(95.0, saved.get(0).getOriginalPriceUsd());
    }

    @Test
    void getAllProductsWithCalculatedPrice_ShouldCalculateCorrectly() {
        Product p = Product.builder().name("Test").originalPriceUsd(100.0).build();
        when(productRepository.findAll()).thenReturn(List.of(p));

        GlobalConfig config = GlobalConfig.builder().profitPercentage(20.0).build();
        when(configRepository.findById(1L)).thenReturn(Optional.of(config));

        // Sin reglas → usa el margen global (20.0)
        when(profitRuleService.getAllRules()).thenReturn(Collections.emptyList());
        when(profitRuleService.resolveProfit(any(), any())).thenReturn(null);

        // El dólar ahora se pasa como parámetro (1000.0)
        List<Product> result = productService.getAllProductsWithCalculatedPrice(1000.0);

        assertEquals(1, result.size());
        // 100 * 1000 * 1.20 = 120000
        assertEquals(120000.0, result.get(0).getFinalPriceArs());
    }

    @Test
    void deleteProducts_ShouldDeleteInSingleBulkQuery() {
        List<Long> ids = List.of(1L, 2L, 3L);

        productService.deleteProducts(ids);

        verify(productRepository).deleteByIds(ids);
        verify(productRepository, never()).deleteAllById(any());
    }

    @Test
    void deleteProducts_ShouldSkipWhenNullOrEmpty() {
        productService.deleteProducts(null);
        productService.deleteProducts(Collections.emptyList());

        verify(productRepository, never()).deleteByIds(any());
    }

    @Test
    void importProducts_ShouldUseLlmNormalizerWhenConfigured() {
        List<Product> normalized = List.of(
                Product.builder().name("IPHONE 15 BLACK").originalPriceUsd(690.0).category("IPHONE").build(),
                Product.builder().name("IPHONE 15 BLUE").originalPriceUsd(690.0).category("IPHONE").build());
        when(normalizerService.isConfigured()).thenReturn(true);
        when(normalizerService.normalize("raw input")).thenReturn(normalized);

        productService.importProducts("raw input");

        verify(normalizerService).normalize("raw input");
        verify(productRepository).deleteAllInBatch();
        verify(productRepository).bulkInsert(normalized);
    }

    @Test
    void importProducts_ShouldSkipDbUpdateWhenLlmReturnsEmpty() {
        when(normalizerService.isConfigured()).thenReturn(true);
        when(normalizerService.normalize("raw empty")).thenReturn(Collections.emptyList());

        productService.importProducts("raw empty");

        verify(normalizerService).normalize("raw empty");
        verify(productRepository, never()).deleteAllInBatch();
        verify(productRepository, never()).bulkInsert(any());
    }

    @Test
    void importProducts_ShouldParseWhatsAppFormattingOptionalDashTesterBatteryAndSkipLlm() {
        String input = """
                *BUEN DÍA TE DEJO LA LISTA DE HOY*
                ⚠️ *HORARIO DE 10 A 13 HS*

                ► *IPHONE NEW - GTIA OFICIAL 12 MESES*
                ▪️IPHONE 15 128GB SIM/ESIM - *$690*
                BLACK / BLUE

                ▪️IPHONE 16 128GB SIM/ESIM - *$800 ULTIMO*
                BLACK

                ▪️IPHONE 18 PRO 1TB ESIM - *$2020* *LOC*
                SILVER

                ► *IPHONE TESTER (GRADO A) - GTIA 1 MES*
                ▪️IPHONE 16 128GB TESTER - *$655*
                PINK 87% A / PINK 89% A

                ► *SAMSUNG TESTER - USADO COMO NUEVO OPEN BOX $ GARANTIA 1 MES*
                ▪️SAMSUNG S25FE 5G 8/128GB (NEW/OPEN BOX) **$440**
                BLACK

                ▪️SAMSUNG A27 5G 8/256 (NEW/OPEN BOX) *$260*
                BLACK

                ► *XIAOMI - GTIA 3 MESES*
                ▪️XIAOMI REDMI NOTE 17 5G 6/128GB - *$250*
                BLACK / GREEN/AZULADO

                ⚠️ *GARANTÍAS*
                •EN TODOS LOS PRODUCTOS IMPORTADOS 3 MESES.
                """;

        lenient().when(normalizerService.isConfigured()).thenReturn(true);

        productService.importProducts(input);

        verify(normalizerService, never()).normalize(anyString());
        verify(productRepository).deleteAllInBatch();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Product>> captor = ArgumentCaptor.forClass(List.class);
        verify(productRepository).bulkInsert(captor.capture());

        List<Product> saved = captor.getValue();
        assertEquals(10, saved.size());

        assertEquals("IPHONE NEW - GTIA OFICIAL 12 MESES", saved.get(0).getCategory());
        assertEquals("IPHONE 15 128GB SIM/ESIM BLACK", saved.get(0).getName());
        assertEquals(690.0, saved.get(0).getOriginalPriceUsd());
        assertEquals("IPHONE 15 128GB SIM/ESIM BLUE", saved.get(1).getName());
        assertEquals("IPHONE 16 128GB SIM/ESIM BLACK (ULTIMO)", saved.get(2).getName());
        assertEquals(800.0, saved.get(2).getOriginalPriceUsd());
        assertEquals("IPHONE 18 PRO 1TB ESIM SILVER (LOC)", saved.get(3).getName());
        assertEquals(2020.0, saved.get(3).getOriginalPriceUsd());

        assertEquals("IPHONE TESTER (GRADO A) - GTIA 1 MES", saved.get(4).getCategory());
        assertEquals("IPHONE 16 128GB TESTER PINK 87% A", saved.get(4).getName());
        assertEquals(655.0, saved.get(4).getOriginalPriceUsd());
        assertEquals("IPHONE 16 128GB TESTER PINK 89% A", saved.get(5).getName());

        assertEquals("SAMSUNG S25FE 5G 8/128GB (NEW/OPEN BOX) BLACK", saved.get(6).getName());
        assertEquals(440.0, saved.get(6).getOriginalPriceUsd());
        assertEquals("SAMSUNG A27 5G 8/256 (NEW/OPEN BOX) BLACK", saved.get(7).getName());
        assertEquals(260.0, saved.get(7).getOriginalPriceUsd());

        assertEquals("XIAOMI REDMI NOTE 17 5G 6/128GB BLACK", saved.get(8).getName());
        assertEquals("XIAOMI REDMI NOTE 17 5G 6/128GB GREEN/AZULADO", saved.get(9).getName());
        assertEquals(250.0, saved.get(9).getOriginalPriceUsd());
    }

    @Test
    void importProducts_ShouldFallbackToLlmWhenUnparsedProductLinesExist() {
        String input = """
                ► IPHONE
                ▪️IPHONE 15 - $690
                ▪️IPHONE 19 PRO 256GB USD 1500
                """;
        List<Product> normalized = List.of(
                Product.builder().name("IPHONE 15").originalPriceUsd(690.0).category("IPHONE").build(),
                Product.builder().name("IPHONE 19 PRO 256GB").originalPriceUsd(1500.0).category("IPHONE").build());

        when(normalizerService.isConfigured()).thenReturn(true);
        when(normalizerService.normalize(input)).thenReturn(normalized);

        productService.importProducts(input);

        verify(normalizerService).normalize(input);
        verify(productRepository).deleteAllInBatch();
        verify(productRepository).bulkInsert(normalized);
    }
}
