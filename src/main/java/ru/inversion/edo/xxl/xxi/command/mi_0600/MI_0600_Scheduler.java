package ru.inversion.edo.xxl.xxi.command.mi_0600;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import ru.inversion.edo.xxl.xxi.repo.InfRole;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Планировщик исходящих запросов MI_0600.
 * Настройки отдельных видов сведений читаются через InfConfig из БД.
 */
@Configuration
@ConditionalOnProperty(name = "xxl.mi-0600.scheduler.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class MI_0600_Scheduler
{
   private static final Set<Integer> OUTGOING_INF_IDS = Set.of(601, 603, 611);
   private static final String SCAN_INTERVAL = "${xxl.mi-0600.scheduler.fixed-delay:PT5M}";

   private final MI_0600_Repository repository;

   // Предупреждение о ненастроенном маршруте выводим один раз до изменения состояния.
   private final Set<Integer> warnedMissingRoutes = ConcurrentHashMap.newKeySet();

   /**
    * Сначала отправляем уже зарегистрированные запросы, затем регистрируем
    * новую порцию XML.
    * <p>
    * Новые запросы отправляются на следующем запуске.
    */
   @Scheduled(fixedDelayString = SCAN_INTERVAL, initialDelayString = SCAN_INTERVAL)
   void run()
   {
      /* Отправил старое */
      sendPending();

      /* Готовим новое */
      capturePending();
   }

   private void sendPending()
   {
      try {
         repository.sendPending();
      }
      catch( Exception e )
      {
         log.warn("MI_0600: sendPending завершился ошибкой, регистрация XML продолжится", e);
      }
   }

   /** */
   private void capturePending()
   {
      final List<InfConfig> configs;
      try {
         configs = repository.loadInfConfigs(InfRole.Initiator);
      }
      catch( Exception e )
      {
         log.error("MI_0600: не удалось получить настройки видов сведений из БД", e);
         return;
      }

      for( InfConfig config : configs )
      {
         if( config == null || !OUTGOING_INF_IDS.contains(config.infId()) )
             continue;

         if( !config.enabled() )
         {
            warnedMissingRoutes.remove(config.infId());
            continue;
         }

         String route = config.capturePredicate();
         if( route == null || route.isBlank() )
         {
            if( warnedMissingRoutes.add(config.infId()) )
               log.warn("MI_0600: для inf_id={} не задан CAPTURE_PREDICATE, захват отключён", config.infId());
            continue;
         }

         warnedMissingRoutes.remove(config.infId());

         try {
            captureInf(config, route);
         }
         catch( Exception e )
         {
            // Сохраняем исходную SQLException как причину ошибки,
            // чтобы диагностика PostgreSQL оставалась доступной в логах.
            log.error("MI_0600: ошибка регистрации XML: inf_id={}, CAPTURE_PREDICATE={}",
                  config.infId(), route, e);
         }
      }
   }

   /** */
   private void captureInf(InfConfig config, String predicate)
   {
      int maxBatches = config.captureMaxBatches();
      if (maxBatches < 1 || maxBatches > 1000)
         throw new IllegalArgumentException("MI_0600 captureMaxBatches must be 1..1000");

      int capturedFiles = 0;
      int capturedBatches = 0;

      for (int i = 0; i < maxBatches; i++)
      {
         // Каждый вызов открывает свой TaskContext: SELECT FOR UPDATE SKIP LOCKED,
         // ZIP, регистрация MI_REQ, rec_state=1, затем единый COMMIT.
         int count = repository.capturePendingXml(
               config.infId(),
               predicate,
               config.captureMaxFiles(),
               config.captureMaxXmlBytes(),
               config.captureMaxZipBytes());

         if( count == 0 )
            break;

         capturedBatches++;
         capturedFiles += count;
      }

      if( capturedBatches > 0 )
         log.info("MI_0600: зарегистрировано XML: inf_id={}, пакетов={}, файлов={}", config.infId(), capturedBatches, capturedFiles);
   }
}
