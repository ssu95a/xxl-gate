package ru.inversion.edo.xxl.mi.internal.handlers.lic;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Данные из таблицы лицензий
 */
@Component
public class LicensesDataHandler {

    final private LicensesCheckRepository repository;

    public LicensesDataHandler(LicensesCheckRepository repository) {
        this.repository = repository;
    }

    /** */
    @Cacheable( cacheNames = "lic", cacheManager = "longTermCacheManager", key = "'available'" )
    public Set<Integer> availableLicenses(  )
    {
        return new ConcurrentSkipListSet<>(repository.getAvailableLicenses());
    }

}
