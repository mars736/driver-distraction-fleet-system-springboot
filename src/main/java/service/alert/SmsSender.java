package service.alert;

import entity.AlertRecord;

public interface SmsSender {
    /** 真实通道应以 alert.id 作为幂等键。 */
    Delivery send(AlertRecord alert, String phone);

    enum Delivery { SKIPPED_CHANNEL_DISABLED, SENT }
}
