package at.fhtw.paperlessbatch.job;

import at.fhtw.paperlessbatch.business.AccessLogImportService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.UncheckedIOException;

@Slf4j
@Component
@RequiredArgsConstructor
public class AccessLogJob {

    private final AccessLogImportService importService;

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "${batch.cron}", zone = "${batch.time-zone}")
    public void run() {
        log.info("Access log import started");
        try {
            importService.importAll();
            log.info("Access log import finished");
        } catch (DataAccessException | UncheckedIOException e) {
            log.error("Access log import aborted, remaining files stay in the input folder", e);
        }
    }
}
