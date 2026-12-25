package com.salescrm.service.dto;

import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.domain.enumeration.PlatformType;
import java.io.Serializable;
import java.time.Instant;

/**
 * Composite detailed DTO providing complete marketing and customer attribution
 * for front-end dashboards and rich CRM views.
 */
public class LeadDetailedDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String encryptedId;
    private Long leadNumber;
    private com.salescrm.domain.enumeration.LeadQuality leadQuality;
    private String externalId;
    private Instant createdTime;
    private Boolean isOrganic;
    private PlatformType platform;

    /** Picked by a person, or else worked out from the platform. */
    private com.salescrm.domain.enumeration.LeadSource source;
    private String salutation;
    private String address;
    private String district;
    private LeadStatus status;
    private String notes;
    private Instant createdAt;

    // Resolved Customer details
    private Long customerId;
    private String customerName;
    private String phoneNumber;
    private String location;

    // Resolved Marketing Attribution
    private Long adId;
    private String adName;
    private String adExternalId;

    private Long adSetId;
    private String adSetName;

    private Long campaignId;
    private String campaignName;
    private String campaignExternalId;

    private Long leadFormId;
    private String leadFormName;
    private String leadFormExternalId;
    private String adSetExternalId;

    // Everything else Meta sent for this lead
    private String metaPageId;
    /** JSON [{"key","label","value"}] with every Instant Form / export answer. */
    private String metaFormResponses;

    public String getLeadFormExternalId() {
        return leadFormExternalId;
    }

    public void setLeadFormExternalId(String leadFormExternalId) {
        this.leadFormExternalId = leadFormExternalId;
    }

    public String getAdSetExternalId() {
        return adSetExternalId;
    }

    public void setAdSetExternalId(String adSetExternalId) {
        this.adSetExternalId = adSetExternalId;
    }

    public String getMetaPageId() {
        return metaPageId;
    }

    public void setMetaPageId(String metaPageId) {
        this.metaPageId = metaPageId;
    }

    public String getMetaFormResponses() {
        return metaFormResponses;
    }

    public void setMetaFormResponses(String metaFormResponses) {
        this.metaFormResponses = metaFormResponses;
    }

    // Resolved Visa / Candidate Requirements
    private Long preferenceId;
    private String visaType;
    private String age;
    private String educationalQualification;
    private String areYouInterested;
    private String areYouWorking;
    private String email;
    private String city;
    private String leadConfirm;
    private String assignedTo;

    /** Login of the support person this lead is with; empty when there is none. */
    private String supportStaff;

    // Survey / timeline fields
    private String budgetRange;
    private String purchaseTimeline;
    private String closingDate;

    // Financial & Payment Profile
    private String clientBudget;
    private String paymentStatus;
    private String paymentDetails;

    // Academic Profile
    private String studentPercentage;
    private String cgpa;

    public LeadDetailedDTO() {}

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getExternalId() {
        return externalId;
    }

    public void setExternalId(String externalId) {
        this.externalId = externalId;
    }

    public Instant getCreatedTime() {
        return createdTime;
    }

    public void setCreatedTime(Instant createdTime) {
        this.createdTime = createdTime;
    }

    public Boolean getIsOrganic() {
        return isOrganic;
    }

    public void setIsOrganic(Boolean organic) {
        isOrganic = organic;
    }

    public PlatformType getPlatform() {
        return platform;
    }

    public void setPlatform(PlatformType platform) {
        this.platform = platform;
    }

    public LeadStatus getStatus() {
        return status;
    }

    public void setStatus(LeadStatus status) {
        this.status = status;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Long getCustomerId() {
        return customerId;
    }

    public void setCustomerId(Long customerId) {
        this.customerId = customerId;
    }

    public String getCustomerName() {
        return customerName;
    }

    public void setCustomerName(String customerName) {
        this.customerName = customerName;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public void setPhoneNumber(String phoneNumber) {
        this.phoneNumber = phoneNumber;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public Long getAdId() {
        return adId;
    }

    public void setAdId(Long adId) {
        this.adId = adId;
    }

    public String getAdName() {
        return adName;
    }

    public void setAdName(String adName) {
        this.adName = adName;
    }

    public String getAdExternalId() {
        return adExternalId;
    }

    public void setAdExternalId(String adExternalId) {
        this.adExternalId = adExternalId;
    }

    public Long getAdSetId() {
        return adSetId;
    }

    public void setAdSetId(Long adSetId) {
        this.adSetId = adSetId;
    }

    public String getAdSetName() {
        return adSetName;
    }

    public void setAdSetName(String adSetName) {
        this.adSetName = adSetName;
    }

    public Long getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(Long campaignId) {
        this.campaignId = campaignId;
    }

    public String getCampaignName() {
        return campaignName;
    }

    public void setCampaignName(String campaignName) {
        this.campaignName = campaignName;
    }

    public String getCampaignExternalId() {
        return campaignExternalId;
    }

    public void setCampaignExternalId(String campaignExternalId) {
        this.campaignExternalId = campaignExternalId;
    }

    public Long getLeadFormId() {
        return leadFormId;
    }

    public void setLeadFormId(Long leadFormId) {
        this.leadFormId = leadFormId;
    }

    public String getLeadFormName() {
        return leadFormName;
    }

    public void setLeadFormName(String leadFormName) {
        this.leadFormName = leadFormName;
    }

    public Long getPreferenceId() {
        return preferenceId;
    }

    public void setPreferenceId(Long preferenceId) {
        this.preferenceId = preferenceId;
    }

    public String getBudgetRange() {
        return budgetRange;
    }

    public void setBudgetRange(String budgetRange) {
        this.budgetRange = budgetRange;
    }

    public String getPurchaseTimeline() {
        return purchaseTimeline;
    }

    public void setPurchaseTimeline(String purchaseTimeline) {
        this.purchaseTimeline = purchaseTimeline;
    }

    public String getClosingDate() {
        if (closingDate != null && !closingDate.isBlank()) return closingDate;
        return purchaseTimeline;
    }

    public void setClosingDate(String closingDate) {
        this.closingDate = closingDate;
        if (this.purchaseTimeline == null || this.purchaseTimeline.isBlank()) {
            this.purchaseTimeline = closingDate;
        }
    }

    public String getVisaType() {
        return visaType;
    }

    public void setVisaType(String visaType) {
        this.visaType = visaType;
    }

    public String getAge() {
        return age;
    }

    public void setAge(String age) {
        this.age = age;
    }

    public String getEducationalQualification() {
        return educationalQualification;
    }

    public void setEducationalQualification(String educationalQualification) {
        this.educationalQualification = educationalQualification;
    }

    public String getAreYouInterested() {
        return areYouInterested;
    }

    public void setAreYouInterested(String areYouInterested) {
        this.areYouInterested = areYouInterested;
    }

    public String getAreYouWorking() {
        return areYouWorking;
    }

    public void setAreYouWorking(String areYouWorking) {
        this.areYouWorking = areYouWorking;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getCity() {
        return city;
    }

    public void setCity(String city) {
        this.city = city;
    }

    public String getLeadConfirm() {
        return leadConfirm;
    }

    public void setLeadConfirm(String leadConfirm) {
        this.leadConfirm = leadConfirm;
    }

    public String getAssignedTo() {
        return assignedTo;
    }

    public void setAssignedTo(String assignedTo) {
        this.assignedTo = assignedTo;
    }

    public com.salescrm.domain.enumeration.LeadSource getSource() {
        return source;
    }

    public void setSource(com.salescrm.domain.enumeration.LeadSource source) {
        this.source = source;
    }

    public String getSalutation() {
        return salutation;
    }

    public String getAddress() {
        return address;
    }

    public String getDistrict() {
        return district;
    }

    public void setPersonal(LeadPersonalDTO personal) {
        this.salutation = personal.salutation();
        this.address = personal.address();
        this.district = personal.district();
    }

    public String getSupportStaff() {
        return supportStaff;
    }

    public void setSupportStaff(String supportStaff) {
        this.supportStaff = supportStaff;
    }

    public com.salescrm.domain.enumeration.LeadQuality getLeadQuality() {
        return leadQuality;
    }

    public void setLeadQuality(com.salescrm.domain.enumeration.LeadQuality leadQuality) {
        this.leadQuality = leadQuality;
    }

    public Long getLeadNumber() {
        return leadNumber;
    }

    public void setLeadNumber(Long leadNumber) {
        this.leadNumber = leadNumber;
    }

    public String getEncryptedId() {
        if (encryptedId != null) {
            return encryptedId;
        }
        return id != null ? com.salescrm.service.util.LeadIdCrypto.encrypt(id) : null;
    }

    public void setEncryptedId(String encryptedId) {
        this.encryptedId = encryptedId;
    }

    public String getClientBudget() {
        return clientBudget != null ? clientBudget : budgetRange;
    }

    public void setClientBudget(String clientBudget) {
        this.clientBudget = clientBudget;
        if (this.budgetRange == null) {
            this.budgetRange = clientBudget;
        }
    }

    public String getPaymentStatus() {
        return paymentStatus;
    }

    public void setPaymentStatus(String paymentStatus) {
        this.paymentStatus = paymentStatus;
    }

    public String getPaymentDetails() {
        return paymentDetails;
    }

    public void setPaymentDetails(String paymentDetails) {
        this.paymentDetails = paymentDetails;
    }

    public String getStudentPercentage() {
        return studentPercentage != null ? studentPercentage : cgpa;
    }

    public void setStudentPercentage(String studentPercentage) {
        this.studentPercentage = studentPercentage;
        this.cgpa = studentPercentage;
    }

    public String getCgpa() {
        return cgpa != null ? cgpa : studentPercentage;
    }

    public void setCgpa(String cgpa) {
        this.cgpa = cgpa;
        this.studentPercentage = cgpa;
    }
}
