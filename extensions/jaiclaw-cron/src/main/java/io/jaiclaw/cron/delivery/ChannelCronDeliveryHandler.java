package io.jaiclaw.cron.delivery;

import io.jaiclaw.channel.ChannelAdapter;
import io.jaiclaw.channel.ChannelMessage;
import io.jaiclaw.channel.ChannelRegistry;
import io.jaiclaw.channel.DeliveryResult;
import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.core.model.CronJobResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.UUID;

/**
 * Default {@link CronDeliveryHandler}: sends a successful run's response text to the job's
 * {@code deliveryChannel} (a channel id in the {@link ChannelRegistry}), addressed to
 * {@code deliveryTarget} as the peer id (chat id, e-mail address, Slack channel, ...).
 *
 * <p>Nothing is sent when:
 * <ul>
 *   <li>the run failed,</li>
 *   <li>the job has no {@code deliveryChannel} or no {@code deliveryTarget},</li>
 *   <li>the response is null or blank, or</li>
 *   <li>the stripped response equals {@link #NO_UPDATE} — so a prompt can say
 *       "reply NO_UPDATE if nothing changed" and quiet runs stay quiet.</li>
 * </ul>
 */
public class ChannelCronDeliveryHandler implements CronDeliveryHandler {

    /** Response sentinel meaning "nothing worth delivering". */
    public static final String NO_UPDATE = "NO_UPDATE";

    private static final Logger log = LoggerFactory.getLogger(ChannelCronDeliveryHandler.class);

    private final ChannelRegistry channelRegistry;

    public ChannelCronDeliveryHandler(ChannelRegistry channelRegistry) {
        this.channelRegistry = channelRegistry;
    }

    @Override
    public void deliver(CronJob job, CronJobResult result) {
        if (!(result instanceof CronJobResult.Success success)) return;
        String channelId = job.deliveryChannel();
        if (channelId == null || channelId.isBlank()) return;

        String response = success.agentResponse();
        if (response == null || response.isBlank() || NO_UPDATE.equals(response.strip())) {
            log.debug("Cron job '{}' produced no update — nothing delivered", job.name());
            return;
        }
        String target = job.deliveryTarget();
        if (target == null || target.isBlank()) {
            log.warn("Cron job '{}' ({}) has deliveryChannel '{}' but no deliveryTarget — not delivered",
                    job.name(), job.id(), channelId);
            return;
        }
        Optional<ChannelAdapter> adapter = channelRegistry.get(channelId);
        if (adapter.isEmpty()) {
            log.warn("Cron job '{}' ({}): delivery channel '{}' is not registered (available: {})",
                    job.name(), job.id(), channelId, channelRegistry.channelIds());
            return;
        }
        ChannelMessage message = ChannelMessage.outbound(
                UUID.randomUUID().toString(), channelId, null, target, response);
        DeliveryResult delivery = adapter.get().sendMessage(message);
        if (delivery instanceof DeliveryResult.Failure failure) {
            log.warn("Cron job '{}' ({}): delivery to {}:{} failed [{}] {}",
                    job.name(), job.id(), channelId, target, failure.errorCode(), failure.message());
        } else {
            log.info("Cron job '{}' ({}): delivered result to {}:{}", job.name(), job.id(), channelId, target);
        }
    }
}
