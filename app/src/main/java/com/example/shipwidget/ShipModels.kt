package com.example.shipwidget

data class ShipApiResponse(
    val time_stamp: String?,
    val status: String?,
    val result: Int?,
    val data: List<PortData>?
)

data class PortData(
    val pamId: String?,
    val pamDesc: String?,
    val statisticsList: List<ShipStatistics>?
)

data class ShipStatistics(
    val vbtDesc: String?,
    val spmVvyDesc: String?,
    val operateTypeDesc: String?,
    val planLoadAndUnloadNum: String?,
    val actualLoadAndUnloadNum: String?,
    val remainingTime: Double?,
    val colorValue: String?
)
