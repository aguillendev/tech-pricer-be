package com.techpricer.repository;

import com.techpricer.model.Product;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Types;
import java.util.List;

@RequiredArgsConstructor
public class ProductRepositoryCustomImpl implements ProductRepositoryCustom {

    private static final int BATCH_SIZE = 100;
    private static final String INSERT_SQL =
            "INSERT INTO products (name, original_price_usd, category, final_price_ars) VALUES (?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void bulkInsert(List<Product> products) {
        if (products == null || products.isEmpty()) {
            return;
        }

        jdbcTemplate.batchUpdate(INSERT_SQL, products, BATCH_SIZE, (ps, product) -> {
            ps.setString(1, product.getName());
            if (product.getOriginalPriceUsd() != null) {
                ps.setDouble(2, product.getOriginalPriceUsd());
            } else {
                ps.setNull(2, Types.DOUBLE);
            }
            ps.setString(3, product.getCategory());
            if (product.getFinalPriceArs() != null) {
                ps.setDouble(4, product.getFinalPriceArs());
            } else {
                ps.setNull(4, Types.DOUBLE);
            }
        });
    }
}
