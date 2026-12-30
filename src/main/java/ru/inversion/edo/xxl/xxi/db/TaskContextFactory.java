package ru.inversion.edo.xxl.xxi.db;

import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import ru.inversion.tc.TaskContext;

@Configuration
public class TaskContextFactory
{
    /** Существующий prototype для всех обычных XXL-потоков. */
    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public TaskContext taskContext()
    {
        return config(new TaskContext());
    }

   /**
    * Создаёт отдельный TaskContext под XXI-пользователем.
    * <p>
    * Аутентификация выполняется через техническое соединение
    * XxiDataSource, после чего TaskContext получает соединение
    * непосредственно под проверенным пользователем XXI.
    * <p>
    * Применяется при аутентификации WEB пользователя
    */
    public TaskContext create( String login, String password )
    {
        return config(new TaskContext( login, password, null ));
    }

    /** */
    private static TaskContext config( TaskContext tc )
    {
        tc.assignAppTitle("xxl-gate");
        return tc;
    }
}