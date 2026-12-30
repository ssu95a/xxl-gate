package ru.inversion.edo.xxl.xxi.db;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.inversion.db.session.xxi.ConnectorBase;
import ru.inversion.utils.security.PasswordAuthenticationCleaner;

import javax.sql.DataSource;
import java.net.PasswordAuthentication;
import java.util.Objects;
import java.util.StringJoiner;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DataSourceProperties.class)
public class XxiDataSourceConfiguration
{
   /** Штатный Hikari-пул  */
   @Bean(name = "xxiHikariDataSource", destroyMethod = "close")
   @ConfigurationProperties("spring.datasource.hikari")
   public HikariDataSource xxiHikariDataSource( DataSourceProperties properties )
   {
      return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
   }


   /**
    * <h6>Непуленный DataSource встроенного технического пользователя XXI</h6>
    * <p>
    * Используется для поддержки механизма псевдосоединения.
    * При подключении пользователя XXI.
    * <p>
    * Параметры технического пользователя берутся из JInvCommon объектов.
    */
   @Bean(name = "xxiAuthenticationDataSource")
   public DataSource xxiAuthenticationDataSource( DataSourceProperties properties )
   {
      final PasswordAuthentication authentication = ConnectorBase.getTechUserAuth();

      try( PasswordAuthenticationCleaner ignored = new PasswordAuthenticationCleaner(authentication) )
      {
         DriverManagerDataSource dataSource = new DriverManagerDataSource();
         String url = withoutPostgresCallMode(properties.determineUrl());

         dataSource.setUrl(url);
         dataSource.setConnectionProperties(XxiDataSource.connectionProperties(url));
         dataSource.setDriverClassName( properties.determineDriverClassName() );
         dataSource.setUsername( authentication.getUserName() );
         dataSource.setPassword( String.valueOf(authentication.getPassword()) );

         return dataSource;
      }
   }

   /**
    * <h6>Основной DataSource приложения.</h6>
    * <p>
    * <ul>
    * <li>Обычный getConnection() делегируется Hikari.
    * <li>Credential-вариант создаёт отдельное XXI-соединение.
    * </ul>
    */
   @Bean(name = "dataSource")
   @Primary
   public DataSource dataSource(
           @Qualifier("xxiHikariDataSource")
           HikariDataSource delegate,
           @Qualifier("xxiAuthenticationDataSource")
           DataSource authDataSource,
           DataSourceProperties properties
   )
   {
      String poolUrl = delegate.getJdbcUrl();
      String effectiveUrl = withoutPostgresCallMode(poolUrl);
      if (!Objects.equals(poolUrl, effectiveUrl))
         delegate.setJdbcUrl(effectiveUrl);
      delegate.getDataSourceProperties().putAll(XxiDataSource.connectionProperties(effectiveUrl));

      return new XxiDataSource( delegate, authDataSource, withoutPostgresCallMode(properties.determineUrl()) );
   }

   /** Убирает старую настройку режима CALL из URL, у которого в pgJDBC приоритет над Properties. */
   private static String withoutPostgresCallMode(String url)
   {
      if (url == null || !url.startsWith("jdbc:postgresql:"))
         return url;

      int queryStart = url.indexOf('?');
      if (queryStart < 0)
         return url;

      String key = XxiDataSource.PG_CALL_MODE_PROPERTY;
      var retained = new StringJoiner("&");
      for (String parameter : url.substring(queryStart + 1).split("&")) {
         if (!parameter.isEmpty() && !parameter.equals(key) && !parameter.startsWith(key + "="))
            retained.add(parameter);
      }

      return retained.length() == 0 ? url.substring(0, queryStart) : url.substring(0, queryStart + 1) + retained;
   }
}
