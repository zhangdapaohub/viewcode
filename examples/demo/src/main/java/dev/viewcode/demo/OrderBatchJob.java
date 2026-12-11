package dev.viewcode.demo;

public class OrderBatchJob {
    private final OrderService orderService;

    public OrderBatchJob(OrderService orderService) { this.orderService = orderService; }

    public Order processImportedOrder(String sku, int quantity) {
        return orderService.createOrder(sku, quantity);
    }
}
