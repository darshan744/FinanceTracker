package com.financetracker.core.model

/**
 * Semantic kind of a category so analytics never mix investments or transfers
 * into spending totals.
 */
enum class CategoryKind(val label: String) {
    EXPENSE("Expense"),
    INCOME("Income"),
    INVESTMENT("Investment"),
    TRANSFER("Transfer"),
}

/**
 * Kind of identifier stored in `merchant_alias`.
 * VPA (UPI ID) is always preferred over display name.
 */
enum class AliasType {
    VPA,
    CLEANED_NAME,
}

data class CategorySeed(
    val name: String,
    val kind: CategoryKind,
)

data class BuiltInMerchant(
    val canonicalName: String,
    val businessType: String,
    val defaultCategoryName: String,
    val tokens: Set<String>,
)

/**
 * Starter categories and built-in Indian merchants tailored for UPI-only usage
 * and occasional automatic loan payments.
 */
object DefaultSeeds {
    val categories: List<CategorySeed> = listOf(
        // Expense
        CategorySeed("Food & Dining", CategoryKind.EXPENSE),
        CategorySeed("Chai & Snacks", CategoryKind.EXPENSE),
        CategorySeed("Groceries", CategoryKind.EXPENSE),
        CategorySeed("Shopping", CategoryKind.EXPENSE),
        CategorySeed("Transport", CategoryKind.EXPENSE),
        CategorySeed("Bills & Utilities", CategoryKind.EXPENSE),
        CategorySeed("Loan EMI", CategoryKind.EXPENSE),
        CategorySeed("Subscriptions", CategoryKind.EXPENSE),
        CategorySeed("Health", CategoryKind.EXPENSE),
        CategorySeed("Other Expense", CategoryKind.EXPENSE),
        // Income
        CategorySeed("Salary", CategoryKind.INCOME),
        CategorySeed("Refund / Reversal", CategoryKind.INCOME),
        CategorySeed("Interest", CategoryKind.INCOME),
        CategorySeed("Other Income", CategoryKind.INCOME),
        // Investment
        CategorySeed("Mutual Funds", CategoryKind.INVESTMENT),
        CategorySeed("Stocks", CategoryKind.INVESTMENT),
        CategorySeed("FD / RD", CategoryKind.INVESTMENT),
        // Transfer
        CategorySeed("Own Account Transfer", CategoryKind.TRANSFER),
        CategorySeed("Shared / Reimbursement", CategoryKind.TRANSFER),
    )

    val builtInMerchants: List<BuiltInMerchant> = listOf(
        BuiltInMerchant("Swiggy", "Food Delivery", "Food & Dining", setOf("swiggy")),
        BuiltInMerchant("Zomato", "Food Delivery", "Food & Dining", setOf("zomato")),
        BuiltInMerchant("DMart", "Supermarket", "Groceries", setOf("dmart", "avenue supermarts")),
        BuiltInMerchant("Blinkit", "Quick Commerce", "Groceries", setOf("blinkit", "grofers")),
        BuiltInMerchant("Zepto", "Quick Commerce", "Groceries", setOf("zepto")),
        BuiltInMerchant("BigBasket", "Groceries", "Groceries", setOf("bigbasket")),
        BuiltInMerchant("Amazon", "Online Shopping", "Shopping", setOf("amazon", "amzn")),
        BuiltInMerchant("Flipkart", "Online Shopping", "Shopping", setOf("flipkart")),
        BuiltInMerchant("Myntra", "Fashion", "Shopping", setOf("myntra")),
        BuiltInMerchant("Uber", "Ride Hailing", "Transport", setOf("uber")),
        BuiltInMerchant("Ola", "Ride Hailing", "Transport", setOf("ola cabs", "olacabs")),
        BuiltInMerchant("Rapido", "Ride Hailing", "Transport", setOf("rapido")),
        BuiltInMerchant("IRCTC", "Rail Travel", "Transport", setOf("irctc")),
        BuiltInMerchant("Jio", "Telecom", "Bills & Utilities", setOf("jio", "reliance jio")),
        BuiltInMerchant("Airtel", "Telecom", "Bills & Utilities", setOf("airtel")),
        BuiltInMerchant("BESCOM", "Electricity", "Bills & Utilities", setOf("bescom")),
        BuiltInMerchant("Netflix", "Streaming", "Subscriptions", setOf("netflix")),
        BuiltInMerchant("Spotify", "Streaming", "Subscriptions", setOf("spotify")),
        BuiltInMerchant("BookMyShow", "Entertainment", "Subscriptions", setOf("bookmyshow")),
        BuiltInMerchant("Apollo Pharmacy", "Pharmacy", "Health", setOf("apollo pharmacy", "apollopharmacy")),
        BuiltInMerchant("Zerodha", "Brokerage", "Stocks", setOf("zerodha")),
        BuiltInMerchant("Groww", "Investing", "Mutual Funds", setOf("groww")),
    )
}
