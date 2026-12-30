package ru.inversion.edo.xxl.xxi.command.response;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Выбирает предобработчик исходящего ответа по ВС. */
@Component
@RequiredArgsConstructor
public final class XxiResponsePreprocessorFactory
{
   private final Mi0202ResponsePreprocessor mi0202;

   public Optional<XxiResponsePreprocessor> findByInfId(int infId)
   {
      return infId == Mi0202ResponsePreprocessor.INF_ID ? Optional.of(mi0202) : Optional.empty();
   }
}
