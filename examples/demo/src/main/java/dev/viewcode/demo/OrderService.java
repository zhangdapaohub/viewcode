package dev.viewcode.demo;

import org.springframework.stereotype.Service;

@Service
public class OrderService {
    private final InventoryClient inventoryClient;
    private final OrderRepository orderRepository;

    public OrderService(InventoryClient inventoryClient, OrderRepository orderRepository) {
        this.inventoryClient = inventoryClient;
        this.orderRepository = orderRepository;
    }

    public Order createOrder(String sku, int quantity) {
        validateOrder(sku, quantity);
        int total = calculateTotal(sku, quantity);
        if (inventoryClient.hasStock(sku, quantity)) {
            inventoryClient.reserve(sku, quantity);
        } else {
            throw new IllegalStateException("Insufficient stock");
        }
        return orderRepository.save(new Order(sku, quantity, total));
    }

    public Order findOrder(String id) {
        return orderRepository.findById(id);
    }

    private void validateOrder(String sku, int quantity) {
        if (sku == null || sku.isBlank()) throw new IllegalArgumentException("SKU is required");
        if (quantity < 1) throw new IllegalArgumentException("Quantity must be positive");
    }

    private int calculateTotal(String sku, int quantity) {
        return sku.length() * quantity;
    }
}
