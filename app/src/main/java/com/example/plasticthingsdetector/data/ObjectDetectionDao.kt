package com.example.plasticthingsdetector.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface ObjectDetectionDao {
    @Insert
    suspend fun insertDetection(detection: ObjectDetectionEntity)

    @Query("SELECT * FROM detections")
    suspend fun getAllDetections(): List<ObjectDetectionEntity>
}