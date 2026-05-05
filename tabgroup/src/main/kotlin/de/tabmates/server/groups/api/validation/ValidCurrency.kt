package de.tabmates.server.groups.api.validation

import de.tabmates.server.groups.service.CurrencyService
import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

@Target(AnnotationTarget.FIELD, AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [CurrencyValidator::class])
annotation class ValidCurrency(
    val message: String = "must be a valid currency code supported by the server",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class CurrencyValidator(
    private val currencyService: CurrencyService,
) : ConstraintValidator<ValidCurrency, String?> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        if (value == null) return true
        return currencyService.getCurrencies().any { it.code == value }
    }
}
