package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.data.AppModel

interface AppFilterHelper {
    fun onAppFiltered(items:List<AppModel>)
}