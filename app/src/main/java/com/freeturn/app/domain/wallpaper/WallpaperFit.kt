package com.freeturn.app.domain.wallpaper

/** Как фоновое изображение/GIF вписывается в экран главного экрана. */
enum class WallpaperFit(val id: String) {
    /** Растянуть по всей площади (возможны искажения пропорций). */
    STRETCH("stretch"),

    /** Заполнить с обрезкой (сохранить пропорции) - по умолчанию. */
    CROP("crop"),

    /** Показать целиком, вписав в экран. */
    CONTAIN("contain");

    companion object {
        fun fromId(id: String?): WallpaperFit = entries.firstOrNull { it.id == id } ?: CROP
    }
}
