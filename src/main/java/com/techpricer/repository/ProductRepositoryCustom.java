package com.techpricer.repository;

import com.techpricer.model.Product;
import java.util.List;

public interface ProductRepositoryCustom {
    void bulkInsert(List<Product> products);
}
