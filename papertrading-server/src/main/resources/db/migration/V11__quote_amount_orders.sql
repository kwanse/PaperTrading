-- A rejected budget order has no executed base quantity. The requested budget remains in its receipt.
ALTER TABLE paper_orders DROP CONSTRAINT paper_orders_quantity_check;
ALTER TABLE paper_orders ADD CHECK (quantity > 0 OR (NOT filled AND quantity = 0 AND receipt->>'amount' IS NOT NULL));
