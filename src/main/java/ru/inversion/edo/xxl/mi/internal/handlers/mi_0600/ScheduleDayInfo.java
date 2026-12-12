package ru.inversion.edo.xxl.mi.internal.handlers.mi_0600;

import java.time.LocalDate;
import java.time.LocalTime;

/** WSP 600, расписание одного дня из БД для ответа MI. */
public record ScheduleDayInfo(

   boolean useSchedule,

   boolean isWorkday,

   LocalTime beginTime,

   LocalTime endTime,

   LocalDate resolvedDate

   )
{
   /** Создаёт рабочий день без границ времени для режима с отключённым расписанием. */
   public ScheduleDayInfo( boolean useSchedule, LocalDate resolvedDate )
   {
      this( useSchedule, true, null, null, resolvedDate );
   }
}
