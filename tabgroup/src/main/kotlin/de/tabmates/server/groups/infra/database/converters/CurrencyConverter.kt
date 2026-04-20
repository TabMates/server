package de.tabmates.server.groups.infra.database.converters

import jakarta.persistence.AttributeConverter
import jakarta.persistence.Converter
import java.util.Currency

@Converter(autoApply = false)
class CurrencyConverter : AttributeConverter<Currency, String> {
    override fun convertToDatabaseColumn(attribute: Currency?): String? = attribute?.currencyCode

    override fun convertToEntityAttribute(dbData: String?): Currency? = dbData?.let { Currency.getInstance(it) }
}
