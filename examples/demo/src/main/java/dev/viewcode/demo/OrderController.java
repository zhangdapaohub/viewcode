package dev.viewcode.demo;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/orders")
public class OrderController {
    private final OrderService orderService;

    public OrderController(OrderService orderService) { this.orderService = orderService; }

    @PostMapping
    public Order createOrder(String sku, int quantity) {
        return orderService.createOrder(sku, quantity);
    }

    @GetMapping("/{id}")
    public Order getOrder(String id) {
        return orderService.findOrder(id);
    }
}
