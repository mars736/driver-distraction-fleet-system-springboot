CREATE TABLE IF NOT EXISTS transport_order_dispatch_fleet (
    order_id BIGINT NOT NULL,
    fleet_id BIGINT NOT NULL,
    PRIMARY KEY (order_id, fleet_id),
    KEY idx_dispatch_scope_fleet (fleet_id),
    CONSTRAINT fk_dispatch_scope_order FOREIGN KEY (order_id) REFERENCES transport_order(id) ON DELETE CASCADE,
    CONSTRAINT fk_dispatch_scope_fleet FOREIGN KEY (fleet_id) REFERENCES fleet(id) ON DELETE RESTRICT
) COMMENT '运输订单明确授权的承运车队，无记录时沿用订单所属车队';
