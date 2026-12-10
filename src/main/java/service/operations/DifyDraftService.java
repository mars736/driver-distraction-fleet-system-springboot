package service.operations;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import common.exception.BusinessException;
import common.response.PageResult;
import dto.operations.DifyAgent.*;
import dto.operations.TransportOrders.Draft;
import dto.operations.TransportOrders.TransportOrderCandidate;
import lombok.RequiredArgsConstructor;
import mapper.DifyAgentMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static service.operations.OperationsAccess.*;

@Service
@RequiredArgsConstructor
public class DifyDraftService {
    private final DifyAgentMapper mapper;
    private final TransportOrderService orders;
    private final ObjectMapper json;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Preview<Draft> previewOrder(Draft request) {
        return save(orders.preview(request));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<TransportOrderCandidate> orderCandidates(String id, Long driverId, int page, int size) {
        var draft = mapper.findDraft(id, admin().userId());
        check(draft != null && draft.action() == Action.ORDER, 404, "订单草稿不存在或已清理");
        check(draft.result() == null, 409, "订单草稿已确认，请查询正式订单的候选司机");
        check(now().isBefore(draft.expiresAt()), 409, "草稿已过期，请重新生成");
        return orders.previewCandidates(decode(draft.payload(), Draft.class), driverId, page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Confirmation confirm(String id) {
        var draft = mapper.lockDraft(id, admin().userId());
        if (draft == null) { throw new BusinessException(404, "草稿不存在或已清理"); }
        if (draft.result() != null) {
            return new Confirmation(id, draft.action(), decode(draft.result(), JsonNode.class));
        }
        check(now().isBefore(draft.expiresAt()), 409, "草稿已过期，请重新生成");
        Object result = createOrder(decode(draft.payload(), Draft.class));
        if (mapper.completeDraft(id, encode(result)) != 1) {
            throw new IllegalStateException("Agent 确认回执写入失败");
        }
        return new Confirmation(id, draft.action(), result);
    }

    private Object createOrder(Draft draft) {
        var order = orders.createForAgent(draft);
        return Map.of("orderId", order.id(), "orderNo", order.orderNo(), "status", order.status(),
                "version", order.version(), "dispatchFleetIds", orders.dispatchFleets(order));
    }

    private <T> Preview<T> save(T payload) {
        var at = now().truncatedTo(ChronoUnit.MILLIS);
        mapper.purgeOldDrafts(at.minusDays(1));
        var id = UUID.randomUUID().toString();
        var expiresAt = at.plusMinutes(30);
        if (mapper.saveDraft(new DraftRow(id, admin().userId(), Action.ORDER, encode(payload), expiresAt, null)) != 1) {
            throw new IllegalStateException("Agent 草稿写入失败");
        }
        return new Preview<>(id, expiresAt, payload);
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法保存 Agent 草稿或回执", exception);
        }
    }

    private <T> T decode(String payload, Class<T> type) {
        try {
            return json.readValue(payload, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法读取 Agent 草稿或回执", exception);
        }
    }
}
