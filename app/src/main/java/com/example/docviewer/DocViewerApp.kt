package com.example.docviewer

import android.app.Application
import android.util.Log

class DocViewerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            System.setProperty(
                "org.apache.poi.javax.xml.stream.XMLInputFactory",
                "com.fasterxml.aalto.stax.InputFactoryImpl"
            )
            System.setProperty(
                "org.apache.poi.javax.xml.stream.XMLOutputFactory",
                "com.fasterxml.aalto.stax.OutputFactoryImpl"
            )
            System.setProperty(
                "org.apache.poi.javax.xml.stream.XMLEventFactory",
                "com.fasterxml.aalto.stax.EventFactoryImpl"
            )
            Log.i("DocViewerApp", "Aalto StAX factories registered successfully")
        } catch (e: Exception) {
            Log.e("DocViewerApp", "Failed to register Aalto StAX factories", e)
        }
    }
}
