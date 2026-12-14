package ru.inversion.edo.xxl.mi.internal.handlers.mi_0600;

import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.U;

import java.net.URL;
import java.time.LocalDate;
import java.util.Map;

/** WSP 600, XXL -> БД. Читает расписание обмена через MI_0600_Api.get_schedule_config. */
@Repository
public class MI_0600_InternalRepository {

   private static final URL DEF_XML = MI_0600_InternalRepository.class.getResource("plsql/def.xml");

   private final XxiRepositoryExecutor db;

   /** Подключает сессию БД для чтения расписания WSP 600. */
   public MI_0600_InternalRepository( XxiRepositoryExecutor db ) {
      this.db = db;
   }

   /** Запрашивает календарный день для ответа MI. */
   public ScheduleDayInfo getSchedule(LocalDate dateOn )
   {
      return db.execute("getSchedule", Map.of(), tc -> readSchedule( tc, dateOn ));
   }

   /** Читает признак расписания, рабочий день и время из OUT-параметров БД. */
   private ScheduleDayInfo readSchedule(TaskContext tc, LocalDate dateOn )
   {
      try( IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML).name("mi_0600_api.get_schedule_config").build().set("on_date", dateOn).execute() )
      {
         Integer retVal = call.getReturnValue();
         String retInf = call.get("ret_info");

         if( retVal == null || retVal != 0 )
             throw Errors.xxiCallFailed( "mi_0600_api.get_schedule_config", 0L, U.nvl( retVal, -1), retInf, null );

         Boolean useSchedule = call.get("use_schedule");

         if( useSchedule == null )
             throw Errors.xxiCallFailed( "mi_0600_api.get_schedule_config", 0L, retVal, "out parameter 'use_schedule' is null", null );

         if( useSchedule )
            return new ScheduleDayInfo( useSchedule, call.get("is_workday"), call.get("begin_time"), call.get("end_time"), call.get("resolved_date") );
         else
            return new ScheduleDayInfo( useSchedule, call.get("resolved_date") );
      }
   }
}
