package ru.inversion.edo.xxl.mi.internal.handlers.mi_0600;

import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.U;

import java.net.URL;
import java.sql.CallableStatement;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.Map;

/** WSP 600, XXL -> БД. Читает расписание обмена через MI_0600_Api.get_schedule_config. */
@Repository
public class MI_0600_InternalRepository {

   private static final URL DEF_XML = MI_0600_InternalRepository.class.getResource("plsql/def.xml");
   private static final String OPERATION = "mi_0600_api.get_schedule_config";
   private static final String ORACLE_CALL = "{call " + OPERATION + "(?, ?, ?, ?, ?, ?, ?, ?, ?)}";
   private static final DateTimeFormatter ORACLE_TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
         .withResolverStyle(ResolverStyle.STRICT);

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
   private ScheduleDayInfo readSchedule(TaskContext tc, LocalDate dateOn ) throws SQLException
   {
      if (tc.isOracle())
         return readOracleSchedule(tc, dateOn);

      try( IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML).name(OPERATION).build().set("on_date", dateOn).execute() )
      {
         Integer retVal = call.getReturnValue();
         String retInf = call.get("ret_info");

         if( retVal == null || retVal != 0 )
             throw Errors.xxiCallFailed( OPERATION, 0L, U.nvl( retVal, -1), retInf, null );

         Boolean useSchedule = call.get("use_schedule");

         if( useSchedule == null )
             throw Errors.xxiCallFailed( OPERATION, 0L, retVal, "out parameter 'use_schedule' is null", null );

         if( useSchedule )
            return new ScheduleDayInfo( useSchedule, call.get("is_workday"), call.get("begin_time"), call.get("end_time"), call.get("resolved_date") );
         else
            return new ScheduleDayInfo( useSchedule, call.get("resolved_date") );
      }
   }

   /** Oracle возвращает время как VARCHAR2 в формате HH:mm и дату как DATE. */
   private static ScheduleDayInfo readOracleSchedule(TaskContext tc, LocalDate dateOn) throws SQLException
   {
      try (CallableStatement call = tc.getConnection().prepareCall(ORACLE_CALL)) {
         call.registerOutParameter(1, Types.INTEGER);
         call.registerOutParameter(2, Types.INTEGER);
         call.registerOutParameter(3, Types.VARCHAR);
         call.registerOutParameter(4, Types.VARCHAR);
         call.registerOutParameter(5, Types.VARCHAR);
         call.registerOutParameter(6, Types.DATE);
         call.registerOutParameter(7, Types.INTEGER);
         call.registerOutParameter(8, Types.VARCHAR);
         if (dateOn == null)
            call.setNull(9, Types.DATE);
         else
            call.setDate(9, Date.valueOf(dateOn));
         call.execute();

         int retCode = call.getInt(7);
         if (call.wasNull() || retCode != 0)
            throw Errors.xxiCallFailed(OPERATION, 0L, retCode == 0 ? -1 : retCode, call.getString(8));

         boolean useSchedule = call.getBoolean(1);
         if (call.wasNull())
            throw Errors.xxiCallFailed(OPERATION, 0L, retCode, "out parameter 'use_schedule' is null");

         Date resolved = call.getDate(6);
         if (resolved == null)
            throw Errors.xxiCallFailed(OPERATION, 0L, retCode, "out parameter 'resolved_date' is null");

         LocalDate resolvedDate = resolved.toLocalDate();
         if (!useSchedule)
            return new ScheduleDayInfo(false, resolvedDate);

         boolean isWorkday = call.getBoolean(2);
         if (call.wasNull())
            throw Errors.xxiCallFailed(OPERATION, 0L, retCode, "out parameter 'is_workday' is null");

         return new ScheduleDayInfo(true, isWorkday, readOracleTime(call.getString(3)),
               readOracleTime(call.getString(4)), resolvedDate);
      }
   }

   private static LocalTime readOracleTime(String value)
   {
      return value == null ? null : LocalTime.parse(value, ORACLE_TIME);
   }
}
