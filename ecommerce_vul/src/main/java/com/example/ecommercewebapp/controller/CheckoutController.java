package com.example.ecommercewebapp.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Controller
public class CheckoutController {

    private static final int MAX_QTY_PER_ITEM = 99;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> cart(HttpSession session) {
        List<Map<String, Object>> cart = (List<Map<String, Object>>) session.getAttribute("cart");
        if (cart == null) {
            cart = new ArrayList<>();
            session.setAttribute("cart", cart);
        }
        return cart;
    }

    private BigDecimal clampDiscount(BigDecimal discount) {
        if (discount == null) {
            return BigDecimal.ZERO;
        }
        if (discount.compareTo(BigDecimal.ZERO) < 0) {
            return BigDecimal.ZERO;
        }
        if (discount.compareTo(BigDecimal.valueOf(100)) > 0) {
            return BigDecimal.valueOf(100);
        }
        return discount;
    }

    private Map<String, Object> loadProduct(String productId) {
    UUID productUuid;
    try {
        productUuid = UUID.fromString(productId);
    } catch (IllegalArgumentException ex) {
        return null;
    }
    List<Map<String, Object>> rows = jdbcTemplate.queryForList(
            "SELECT id, product_name, product_price, voucher_discount, no_of_quantity " +
                    "FROM products WHERE id = ?",
            productUuid
    );
    return rows.isEmpty() ? null : rows.get(0);
}

    private BigDecimal toBigDecimalOrZero(Object value) {
    if (value == null) {
        return BigDecimal.ZERO;
    }
    if (value instanceof BigDecimal bd) {
        return bd;
    }
    String text = value.toString().trim();
    if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
        return BigDecimal.ZERO;
    }
    return new BigDecimal(text);
}

@PostMapping("/cart/add")
    public String addToCart(@RequestParam String productId,
                            @RequestParam(defaultValue = "1") Integer quantity,
                            HttpServletRequest request) {
        Map<String, Object> product = loadProduct(productId);
        if (product == null) {
            return "redirect:/checkout?error=invalid_product";
        }

        int qty = (quantity == null) ? 1 : quantity;
        if (qty <= 0) {
            return "redirect:/checkout?error=invalid_quantity";
        }
        qty = Math.min(qty, MAX_QTY_PER_ITEM);

        BigDecimal catalogPrice = toBigDecimalOrZero(product.get("product_price"));
        String catalogName = String.valueOf(product.get("product_name"));

        Map<String, Object> item = new HashMap<>();
        item.put("productId", product.get("id").toString());
        item.put("productName", catalogName);
        item.put("price", catalogPrice);
        item.put("quantity", qty);
        item.put("discount", clampDiscount(toBigDecimalOrZero(product.get("voucher_discount"))));

        cart(request.getSession(true)).add(item);
        return "redirect:/checkout";
    }

    @GetMapping("/checkout")
    public String checkoutPage(HttpServletRequest request, Model model) {
        HttpSession session = request.getSession(true);
        if (session.getAttribute("userId") == null) {
            return "redirect:/login?next=/checkout";
        }

        List<Map<String, Object>> items = cart(session);
        BigDecimal total = BigDecimal.ZERO;

        for (Map<String, Object> item : items) {
            Map<String, Object> product = loadProduct(String.valueOf(item.get("productId")));
            BigDecimal price = (product != null)
                    ? toBigDecimalOrZero(product.get("product_price"))
                    : (BigDecimal) item.get("price");

            int qty = Math.max(1, Math.min(MAX_QTY_PER_ITEM, (Integer) item.get("quantity")));
            BigDecimal discount = clampDiscount((BigDecimal) item.get("discount"));

            item.put("price", price);
            item.put("quantity", qty);
            item.put("discount", discount);

            BigDecimal lineTotal = price.multiply(BigDecimal.valueOf(qty));
            BigDecimal discountAmt = lineTotal.multiply(discount)
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            BigDecimal discounted = lineTotal.subtract(discountAmt).max(BigDecimal.ZERO);
            total = total.add(discounted);
        }

        model.addAttribute("items", items);
        model.addAttribute("total", total);
        return "checkout";
    }

    @PostMapping("/checkout")
    public String placeOrder(@RequestParam String shippingName,
                             @RequestParam(required = false) String shippingNotes,
                             HttpServletRequest request,
                             Model model) {
        HttpSession session = request.getSession(true);
        Object sessionUserObj = session.getAttribute("userId");
        if (sessionUserObj == null) {
            return "redirect:/login?next=/checkout";
        }
        String effectiveUserId = sessionUserObj.toString();

        List<Map<String, Object>> items = cart(session);
        if (items.isEmpty()) {
            return "redirect:/checkout";
        }

        List<String> createdOrderIds = new ArrayList<>();

        for (Map<String, Object> item : items) {
            Map<String, Object> product = loadProduct(String.valueOf(item.get("productId")));
            if (product == null) {
                continue;
            }

            BigDecimal price = toBigDecimalOrZero(product.get("product_price"));
            String productName = String.valueOf(product.get("name"));

            int qty = (Integer) item.get("quantity");
            if (qty <= 0) {
                continue;
            }
            qty = Math.min(qty, MAX_QTY_PER_ITEM);

            BigDecimal discount = clampDiscount((BigDecimal) item.get("discount"));
            BigDecimal lineTotal = price.multiply(BigDecimal.valueOf(qty));
            BigDecimal discountAmt = lineTotal.multiply(discount)
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            BigDecimal finalTotal = lineTotal.subtract(discountAmt).max(BigDecimal.ZERO);

            String status = "Pending";
            UUID orderId = UUID.randomUUID();

            jdbcTemplate.update(
                    "INSERT INTO orders (id, user_id, product_id, name, product_name, products_bought, " +
                            "voucher_discount, product_price, quantity, total_price, order_date, order_status, shipping_notes) " +
                            "VALUES (?, ?::uuid, ?::uuid, ?, ?, ?, ?, ?, ?, ?, now(), ?, ?)",
                    orderId, effectiveUserId, product.get("id").toString(), shippingName, productName,
                    qty, discount, price, qty, finalTotal, status, shippingNotes
            );
            createdOrderIds.add(orderId.toString());
        }

        session.removeAttribute("cart");
        model.addAttribute("orderIds", createdOrderIds);
        model.addAttribute("shippingNotes", shippingNotes);
        return "order-confirmation";
    }

    @GetMapping("/order/{id}")
    public String viewOrder(@PathVariable String id,
                             HttpSession session,
                             HttpServletResponse response,
                             Model model) {
        Object sessionUserId = session != null ? session.getAttribute("userId") : null;
        Object sessionRole = session != null ? session.getAttribute("role") : null;
        if (sessionUserId == null) {
            return "redirect:/login";
        }

        UUID orderUuid;
        try {
            orderUuid = UUID.fromString(id);
        } catch (IllegalArgumentException ex) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            model.addAttribute("error", "Order not found");
            return "order-confirmation";
        }

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT o.id, o.user_id, o.product_name, o.quantity, o.total_price, o.order_status, " +
                        "o.shipping_notes, o.order_date, u.name, u.lastname, u.email_address " +
                        "FROM orders o JOIN users u ON u.id = o.user_id WHERE o.id = ?",
                orderUuid
        );
        if (rows.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            model.addAttribute("error", "Order not found");
            return "order-confirmation";
        }

        Map<String, Object> order = rows.get(0);
        String ownerId = String.valueOf(order.get("user_id"));
        boolean isAdmin = "admin".equalsIgnoreCase(String.valueOf(sessionRole));
        if (!ownerId.equals(String.valueOf(sessionUserId)) && !isAdmin) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            model.addAttribute("error", "Access denied");
            model.addAttribute("order", null);
            return "order-confirmation";
        }

        model.addAttribute("order", order);
        return "order-confirmation";
    }
}
