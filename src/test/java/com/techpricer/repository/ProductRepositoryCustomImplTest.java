package com.techpricer.repository;

import com.techpricer.model.Product;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductRepositoryCustomImplTest {

    private static final String EXPECTED_SQL =
            "INSERT INTO products (name, original_price_usd, category, final_price_ars) VALUES (?, ?, ?, ?)";

    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private ProductRepositoryCustomImpl repository;

    @Test
    void bulkInsert_ShouldSkipWhenNullOrEmpty() {
        repository.bulkInsert(null);
        repository.bulkInsert(Collections.emptyList());

        verify(jdbcTemplate, never()).batchUpdate(anyString(), anyCollection(), anyInt(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void bulkInsert_ShouldBatchInsertAndBindParameters() throws SQLException {
        Product product = Product.builder()
                .name("IPHONE 15 128GB BLACK")
                .originalPriceUsd(690.0)
                .category("IPHONE NEW")
                .finalPriceArs(null)
                .build();

        Product productWithAllFields = Product.builder()
                .name("SAMSUNG S25")
                .originalPriceUsd(null)
                .category("SAMSUNG")
                .finalPriceArs(1200000.5)
                .build();

        List<Product> products = List.of(product, productWithAllFields);

        repository.bulkInsert(products);

        ArgumentCaptor<ParameterizedPreparedStatementSetter<Product>> setterCaptor =
                ArgumentCaptor.forClass(ParameterizedPreparedStatementSetter.class);

        verify(jdbcTemplate).batchUpdate(
                eq(EXPECTED_SQL),
                eq(products),
                eq(100),
                setterCaptor.capture()
        );

        ParameterizedPreparedStatementSetter<Product> setter = setterCaptor.getValue();

        PreparedStatement ps1 = mock(PreparedStatement.class);
        setter.setValues(ps1, product);
        verify(ps1).setString(1, "IPHONE 15 128GB BLACK");
        verify(ps1).setDouble(2, 690.0);
        verify(ps1).setString(3, "IPHONE NEW");
        verify(ps1).setNull(4, Types.DOUBLE);

        PreparedStatement ps2 = mock(PreparedStatement.class);
        setter.setValues(ps2, productWithAllFields);
        verify(ps2).setString(1, "SAMSUNG S25");
        verify(ps2).setNull(2, Types.DOUBLE);
        verify(ps2).setString(3, "SAMSUNG");
        verify(ps2).setDouble(4, 1200000.5);

        assertEquals(2, products.size());
    }
}
