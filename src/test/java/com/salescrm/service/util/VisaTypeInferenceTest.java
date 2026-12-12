package com.salescrm.service.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class VisaTypeInferenceTest {

    @Test
    void llbAndMbaAreTheirOwnTypes() {
        assertThat(VisaTypeInference.fromNames("SSA_LLB_5Year_Only- Copy", "AS2_ProvenSetup_Fixed_AdvPlus_TN_18-21", "AS2_AdA_RightPath_5Y", null))
            .isEqualTo("LLB_ADMISSION");
        assertThat(VisaTypeInference.fromNames("MBA HighIntent 10 Nov - BLR + Near-BLR TN - Video vs Best Poster"))
            .isEqualTo("MBA_ADMISSION");
    }

    @Test
    void otherCollegeNamesStayDomesticAdmission() {
        assertThat(VisaTypeInference.fromNames("Engineering College Admission 2027")).isEqualTo("DOMESTIC_COLLEGE_ADMISSION");
    }

    @Test
    void usaNamesAreTheUsaVisaDesk() {
        assertThat(VisaTypeInference.fromNames("SSA_USA_F1_2027")).isEqualTo("STUDY_VISA");
        assertThat(VisaTypeInference.fromNames("SSA_LeadGen_USA+UK_TN_12")).isEqualTo("STUDY_VISA");
        assertThat(VisaTypeInference.fromNames("Musa campaign")).isNull();
    }

    @Test
    void studyAndWorkNamesAreRecognised() {
        assertThat(VisaTypeInference.fromNames("SSA_Study_UK_2027")).isEqualTo("STUDY_VISA");
        assertThat(VisaTypeInference.fromNames("Overseas Student Leads")).isEqualTo("STUDY_VISA");
        assertThat(VisaTypeInference.fromNames("SSA_Work_Visa_Germany")).isEqualTo("WORK_VISA");
    }

    @Test
    void workWinsWhenNamesMixTypes() {
        assertThat(VisaTypeInference.fromNames("Work and Study abroad")).isEqualTo("WORK_VISA");
    }

    @Test
    void unrelatedNamesGiveNothing() {
        assertThat(VisaTypeInference.fromNames("SSA_LeadGen_UK_TN_12", "Network ads")).isNull();
        assertThat(VisaTypeInference.fromNames((String) null, "  ")).isNull();
    }

    @Test
    void campaignNameWinsOverAdSetName() {
        assertThat(VisaTypeInference.fromNames("SSA_LeadGen_USA-DS_TN_12Oct26 - Copy", "SSA_AS1_WorkPro_24-32_TNCore_DS-Interest_Oct26"))
            .isEqualTo("STUDY_VISA");
        assertThat(VisaTypeInference.fromNames("SSA_LeadGen_UK_TN_12", "SSA_AS1_WorkPro_24-32")).isEqualTo("WORK_VISA");
    }
}
