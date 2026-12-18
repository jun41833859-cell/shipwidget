package com.example.shipwidget

import com.google.gson.annotations.SerializedName

/**
 * GetMySalary 响应。Gson 不走 Kotlin 构造器，字段可能为 null，故全部声明为可空。
 * 只声明用得到的字段；姓名（name）等不需要的字段不解析、不存储。
 */
data class SalaryApiResponse(
    @SerializedName("OpResult") val opResult: String? = null,
    @SerializedName("ErrorCode") val errorCode: String? = null,
    @SerializedName("ErrorMsg") val errorMsg: String? = null,
    @SerializedName("ServerTime") val serverTime: String? = null,
    @SerializedName("Data") val data: SalaryApiData? = null
)

data class SalaryApiData(
    @SerializedName("totalMoney") val totalMoney: Double? = null,
    @SerializedName("returnData") val returnData: List<SalaryApiBill>? = null
)

data class SalaryApiBill(
    @SerializedName("workDate") val workDate: String? = null,
    @SerializedName("billId") val billId: String? = null,
    @SerializedName("billName") val billName: String? = null,
    @SerializedName("type") val type: String? = null,
    @SerializedName("typeName") val typeName: String? = null,
    @SerializedName("money") val money: Double? = null
)
