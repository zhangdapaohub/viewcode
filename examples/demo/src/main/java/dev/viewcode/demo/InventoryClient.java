package dev.viewcode.demo;

public class InventoryClient {
    public boolean hasStock(String sku, int quantity) { return quantity < 50; }
    public void reserve(String sku, int quantity) { }
}
