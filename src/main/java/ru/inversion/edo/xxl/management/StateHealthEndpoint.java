package ru.inversion.edo.xxl.management;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.XXLApplication;
import ru.inversion.edo.xxl.transport.MiTransportQueues;
import ru.inversion.edo.xxl.xxi.availability.XxiAvailabilityService;
import ru.inversion.edo.xxl.xxi.availability.XxiAvailabilityState;
import ru.inversion.edo.xxl.xxi.availability.XxiDatabaseIdentity;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

/** Снимок подключений XXL для диагностики развёрнутого экземпляра. */
@Component
@WebEndpoint(id = "statehealth")
public class StateHealthEndpoint
{
   private final Environment environment;
   private final HikariDataSource dataSource;
   private final XxiAvailabilityService availability;
   private final ObjectProvider<RabbitProperties> cbsBusProperties;

   public StateHealthEndpoint(Environment environment, @Qualifier("xxiHikariDataSource") HikariDataSource dataSource,
                              XxiAvailabilityService availability, ObjectProvider<RabbitProperties> cbsBusProperties)
   {
      this.environment = environment;
      this.dataSource = dataSource;
      this.availability = availability;
      this.cbsBusProperties = cbsBusProperties;
   }

   @ReadOperation
   public StateHealth state()
   {
      String version = XXLApplication.class.getPackage().getImplementationVersion();
      String httpPort = setting("local.server.port");
      String managementPort = setting("local.management.port");
      var application = new ApplicationState(setting("spring.application.name"),
            version == null ? XXLApplication.VERSION : version, List.of(environment.getActiveProfiles()),
            httpPort, managementPort == null ? httpPort : managementPort);

      var db = availability.currentState();
      var database = new DatabaseState(db.state(), db.checkedAt(), db.sqlState(),
            StateHealthAddresses.databaseTarget(dataSource.getJdbcUrl()), db.lastConnected(), poolState());

      return new StateHealth(application, database, cbsBusState(), miState());
   }

   private PoolState poolState()
   {
      var pool = dataSource.getHikariPoolMXBean();
      return new PoolState(dataSource.getPoolName(), dataSource.isClosed(),
            pool == null ? null : pool.getActiveConnections(),
            pool == null ? null : pool.getIdleConnections(),
            pool == null ? null : pool.getThreadsAwaitingConnection());
   }

   private CbsBusConfiguration cbsBusState()
   {
      RabbitProperties rabbit = cbsBusProperties.getIfAvailable();
      if (rabbit == null)
         return new CbsBusConfiguration(List.of(), null);

      List<String> addresses = rabbit.determineAddresses().stream()
            .map(StateHealthAddresses::brokerAddress)
            .filter(Objects::nonNull)
            .toList();
      return new CbsBusConfiguration(addresses, Objects.requireNonNullElse(rabbit.determineVirtualHost(), "/"));
   }

   private MiConfiguration miState()
   {
      return new MiConfiguration(
            StateHealthAddresses.brokerAddress(setting("mi.transport.host")),
            new MiRabbitConfiguration(StateHealthAddresses.brokerAddress(setting("mi.transport.rabbitmq.host")),
                  setting("mi.transport.rabbitmq.port"), setting("mi.transport.rabbitmq.virtual-host")),
            new MiStorageConfiguration(StateHealthAddresses.httpOrigin(setting("mi.transport.s3.url")),
                  setting("mi.transport.s3.bucket"), setting("mi.transport.s3.region")),
            new MiQueues(setting("mi.transport.default-queue"), MiTransportQueues.OUTGOING_BUSINESS_RESPONSES,
                  resolve(MiTransportQueues.INCOMING_REQUESTS), resolve(MiTransportQueues.INCOMING_RESPONSES)),
            setting("mi.transport.size-threshold"));
   }

   private String setting(String name)
   {
      return resolve("${" + name + ":}");
   }

   private String resolve(String placeholder)
   {
      String value = environment.resolvePlaceholders(placeholder);
      return value.isBlank() || value.contains("${") ? null : value;
   }

   public record StateHealth(ApplicationState xxl, DatabaseState database, CbsBusConfiguration cbsBus,
                             MiConfiguration miTransport) {}

   public record ApplicationState(String name, String version, List<String> activeProfiles,
                                  String httpPort, String managementPort) {}

   public record DatabaseState(XxiAvailabilityState availability, OffsetDateTime checkedAt, String sqlState,
                               String configuredTarget, XxiDatabaseIdentity lastConnected, PoolState pool) {}

   public record PoolState(String name, boolean closed, Integer active, Integer idle, Integer waiting) {}

   public record CbsBusConfiguration(List<String> addresses, String virtualHost) {}

   public record MiConfiguration(String host, MiRabbitConfiguration rabbitMq, MiStorageConfiguration storage,
                                 MiQueues queues, String sizeThresholdBytes) {}

   public record MiRabbitConfiguration(String host, String port, String virtualHost) {}

   public record MiStorageConfiguration(String endpointOrigin, String bucket, String region) {}

   public record MiQueues(String outgoingRequests, String outgoingBusinessResponses,
                          String incomingRequests, String incomingResponses) {}
}
