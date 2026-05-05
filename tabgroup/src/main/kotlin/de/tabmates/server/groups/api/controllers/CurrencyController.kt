package de.tabmates.server.groups.api.controllers

import de.tabmates.server.groups.api.dto.CurrencyDto
import de.tabmates.server.groups.api.dto.CurrencyRatesDto
import de.tabmates.server.groups.api.mappers.toDto
import de.tabmates.server.groups.service.CurrencyService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/currencies")
class CurrencyController(
    private val currencyService: CurrencyService,
) {
    @GetMapping
    fun list(): List<CurrencyDto> {
        return currencyService.getCurrencies().map { it.toDto() }
    }

    @GetMapping("/rates")
    fun rates(): CurrencyRatesDto {
        return currencyService.getRates().toDto()
    }
}
