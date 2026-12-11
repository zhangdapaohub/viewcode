package dev.viewcode.demo;

import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {
    public Order save(Order order) { return order; }
    public Order findById(String id) { return new Order(id, 1, 1); }
}
